package com.multiclouddrive.vfs.service.impl;

import com.multiclouddrive.common.api.ErrorCode;
import com.multiclouddrive.common.exception.BusinessException;
import com.multiclouddrive.common.exception.SqlStateUtils;
import com.multiclouddrive.snapshot.model.NodeStateSnapshot;
import com.multiclouddrive.snapshot.model.OperationType;
import com.multiclouddrive.snapshot.service.OperationSnapshotRecorder;
import com.multiclouddrive.snapshot.service.OperationSnapshotRecorder.NodeChange;
import com.multiclouddrive.vfs.dto.VfsMoveRequest;
import com.multiclouddrive.vfs.dto.VfsMutationResponse;
import com.multiclouddrive.vfs.dto.VfsNodeResponse;
import com.multiclouddrive.vfs.dto.VfsRenameRequest;
import com.multiclouddrive.vfs.entity.VirtualNode;
import com.multiclouddrive.vfs.mapper.VirtualNodeMapper;
import com.multiclouddrive.vfs.model.VfsNodeProjection;
import com.multiclouddrive.vfs.model.VirtualNodeStatus;
import com.multiclouddrive.vfs.model.VirtualNodeType;
import com.multiclouddrive.vfs.service.VfsMutationService;
import com.multiclouddrive.vfs.support.VfsPathSupport;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 逻辑虚拟目录树重命名与批量移动变更服务实现
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class VfsMutationServiceImpl implements VfsMutationService {

    /**
     * 祖先链与子树遍历最大深度上限（与数据库递归 CTE 上限对齐）
     */
    private static final int MAX_ANCESTOR_DEPTH = 1024;

    /**
     * 单条路径或位置更新预期受影响行数
     */
    private static final int SINGLE_AFFECTED_ROW = 1;

    /**
     * 虚拟节点表 Mapper
     */
    private final VirtualNodeMapper virtualNodeMapper;

    /**
     * 同事务操作快照记录服务
     */
    private final OperationSnapshotRecorder operationSnapshotRecorder;

    @Override
    @Transactional(rollbackFor = Exception.class)
    public VfsMutationResponse renameNode(VfsRenameRequest request) {
        if (request == null) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "重命名参数不能为空");
        }
        VfsPathSupport.validateNodeId(request.nodeId());
        long nodeId = request.nodeId();
        String normalizedName = VfsPathSupport.normalizeAndValidateName(request.newName());

        Map<Long, VirtualNode> lockedById = lockNodesAsMap(List.of(nodeId), List.of(nodeId));
        VirtualNode target = requireActiveNode(lockedById.get(nodeId), "虚拟节点不存在或已失效");
        validateActiveAncestorChain(target, lockedById, "虚拟节点或其上级目录已失效");
        if (normalizedName.equals(target.getName())) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "新名称与当前名称一致");
        }
        if (target.getNodeType() == VirtualNodeType.DIR) {
            verifyLockedDescendantsComplete(List.of(nodeId), lockedById);
        }

        String parentPath = resolveParentPath(target.getParentId(), lockedById);
        String newLogicalPath = VfsPathSupport.joinLogicalPath(parentPath, normalizedName);
        VirtualNode conflict = virtualNodeMapper.selectActiveByParentIdAndName(target.getParentId(), normalizedName);
        if (conflict != null && !Objects.equals(conflict.getId(), nodeId)) {
            throw new BusinessException(ErrorCode.CONFLICT, "当前目录下已存在同名节点: " + normalizedName);
        }

        List<DescendantPathUpdate> descendantUpdates = target.getNodeType() == VirtualNodeType.DIR
            ? computeDescendantUpdates(List.of(new RootPathPlan(target, newLogicalPath)), lockedById)
            : List.of();

        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        NodeStateSnapshot beforeState = NodeStateSnapshot.from(target);
        applyLocationUpdate(target.getId(), target.getParentId(), normalizedName, newLogicalPath, now, normalizedName);
        applyDescendantPathUpdates(descendantUpdates, now);

        NodeStateSnapshot afterState = buildUpdatedSnapshot(target, target.getParentId(), normalizedName, newLogicalPath, now);
        String batchId = operationSnapshotRecorder.recordSingle(
            OperationType.RENAME, target.getId(), beforeState, afterState
        );
        VfsNodeResponse response = buildUpdatedNodeResponse(target, target.getParentId(), normalizedName, newLogicalPath, now);

        log.info("重命名虚拟节点成功: batchId={}, nodeId={}, path={}, cascaded={}",
            batchId, nodeId, newLogicalPath, descendantUpdates.size());
        return new VfsMutationResponse(batchId, SINGLE_AFFECTED_ROW, descendantUpdates.size(), List.of(response));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public VfsMutationResponse moveNodes(VfsMoveRequest request) {
        if (request == null) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "移动参数不能为空");
        }
        long targetParentId = request.targetParentId() != null ? request.targetParentId() : -1L;
        VfsPathSupport.validateParentId(targetParentId);
        List<Long> uniqueNodeIds = validateAndDeduplicateNodeIds(request.nodeIds());
        Set<Long> uniqueNodeIdSet = new LinkedHashSet<>(uniqueNodeIds);

        List<Long> seedIds = new ArrayList<>(uniqueNodeIds.size() + 1);
        seedIds.addAll(uniqueNodeIds);
        if (targetParentId > VfsPathSupport.ROOT_PARENT_ID && !uniqueNodeIdSet.contains(targetParentId)) {
            seedIds.add(targetParentId);
        }

        Map<Long, VirtualNode> lockedById = lockNodesAsMap(seedIds, uniqueNodeIds);
        TargetDirectoryContext targetContext = resolveTargetDirectory(targetParentId, lockedById);
        List<VirtualNode> movingNodes = validateAndFilterMovingNodes(
            uniqueNodeIds, uniqueNodeIdSet, targetParentId, targetContext.chainIds(), lockedById
        );

        List<Long> movingDirIds = collectDirectoryIds(movingNodes);
        if (!movingDirIds.isEmpty()) {
            verifyLockedDescendantsComplete(movingDirIds, lockedById);
        }
        validateMoveNameConflicts(movingNodes, targetParentId);

        List<RootPathPlan> topLevelPlans = new ArrayList<>(movingNodes.size());
        List<RootPathPlan> dirRootPlans = new ArrayList<>(movingDirIds.size());
        for (VirtualNode node : movingNodes) {
            String newPath = VfsPathSupport.joinLogicalPath(targetContext.logicalPath(), node.getName());
            RootPathPlan plan = new RootPathPlan(node, newPath);
            topLevelPlans.add(plan);
            if (node.getNodeType() == VirtualNodeType.DIR) {
                dirRootPlans.add(plan);
            }
        }
        List<DescendantPathUpdate> descendantUpdates = dirRootPlans.isEmpty()
            ? List.of()
            : computeDescendantUpdates(dirRootPlans, lockedById);

        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        List<NodeChange> snapshotChanges = new ArrayList<>(topLevelPlans.size());
        List<VfsNodeResponse> affectedNodes = new ArrayList<>(topLevelPlans.size());
        for (RootPathPlan plan : topLevelPlans) {
            VirtualNode node = plan.node();
            NodeStateSnapshot beforeState = NodeStateSnapshot.from(node);
            applyLocationUpdate(node.getId(), targetParentId, node.getName(), plan.newLogicalPath(), now, node.getName());
            NodeStateSnapshot afterState = buildUpdatedSnapshot(node, targetParentId, node.getName(), plan.newLogicalPath(), now);
            snapshotChanges.add(new NodeChange(node.getId(), beforeState, afterState));
            affectedNodes.add(buildUpdatedNodeResponse(node, targetParentId, node.getName(), plan.newLogicalPath(), now));
        }
        applyDescendantPathUpdates(descendantUpdates, now);

        String batchId = operationSnapshotRecorder.recordBatch(OperationType.MOVE, snapshotChanges);
        log.info("批量移动虚拟节点成功: batchId={}, targetParentId={}, movedCount={}, cascaded={}",
            batchId, targetParentId, topLevelPlans.size(), descendantUpdates.size());
        return new VfsMutationResponse(batchId, topLevelPlans.size(), descendantUpdates.size(), affectedNodes);
    }

    private List<Long> validateAndDeduplicateNodeIds(List<Long> rawIds) {
        if (rawIds == null || rawIds.isEmpty()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "待移动节点列表不能为空");
        }
        if (rawIds.size() > VfsMoveRequest.MAX_BATCH_MOVE_SIZE) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "单次批量移动节点数不能超过 200");
        }
        Set<Long> dedup = LinkedHashSet.newLinkedHashSet(rawIds.size());
        for (Long id : rawIds) {
            VfsPathSupport.validateNodeId(id);
            dedup.add(id);
        }
        return new ArrayList<>(dedup);
    }

    private Map<Long, VirtualNode> lockNodesAsMap(Collection<Long> seedIds, Collection<Long> subtreeRootIds) {
        List<VirtualNode> locked = virtualNodeMapper.selectSubtreeAndAncestorsForUpdate(seedIds, subtreeRootIds);
        if (locked == null || locked.isEmpty()) {
            return HashMap.newHashMap(0);
        }
        Map<Long, VirtualNode> byId = HashMap.newHashMap(locked.size());
        for (VirtualNode node : locked) {
            if (node != null && node.getId() != null) {
                byId.put(node.getId(), node);
            }
        }
        return byId;
    }

    private VirtualNode requireActiveNode(VirtualNode node, String notFoundMessage) {
        if (node == null || node.getStatus() != VirtualNodeStatus.ACTIVE) {
            throw new BusinessException(ErrorCode.NOT_FOUND, notFoundMessage);
        }
        return node;
    }

    private TargetDirectoryContext resolveTargetDirectory(long targetParentId, Map<Long, VirtualNode> lockedById) {
        if (targetParentId == VfsPathSupport.ROOT_PARENT_ID) {
            return new TargetDirectoryContext(VfsPathSupport.ROOT_PATH, Set.of());
        }
        VirtualNode targetParent = requireActiveNode(lockedById.get(targetParentId), "目标父目录不存在或已失效");
        if (targetParent.getNodeType() != VirtualNodeType.DIR) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "目标父节点必须是目录");
        }
        Set<Long> chainIds = validateActiveAncestorChain(targetParent, lockedById, "目标父目录或其上级目录已失效");
        chainIds.add(targetParent.getId());
        return new TargetDirectoryContext(targetParent.getLogicalPath(), chainIds);
    }

    private List<VirtualNode> validateAndFilterMovingNodes(
        List<Long> uniqueNodeIds,
        Set<Long> uniqueNodeIdSet,
        long targetParentId,
        Set<Long> targetChainIds,
        Map<Long, VirtualNode> lockedById
    ) {
        List<VirtualNode> movingNodes = new ArrayList<>(uniqueNodeIds.size());
        for (Long nodeId : uniqueNodeIds) {
            VirtualNode node = requireActiveNode(lockedById.get(nodeId), "待移动节点不存在或已失效");
            Set<Long> strictAncestors = validateActiveAncestorChain(node, lockedById, "待移动节点或其上级目录已失效");
            for (Long ancestorId : strictAncestors) {
                if (uniqueNodeIdSet.contains(ancestorId)) {
                    throw new BusinessException(ErrorCode.BAD_REQUEST, "批量移动列表中不能同时包含目录及其子孙节点");
                }
            }
            if (node.getNodeType() == VirtualNodeType.DIR && targetChainIds.contains(node.getId())) {
                throw new BusinessException(ErrorCode.BAD_REQUEST, "不能将目录移动到自身或其子孙目录下: " + node.getName());
            }
            if (!Objects.equals(node.getParentId(), targetParentId)) {
                movingNodes.add(node);
            }
        }
        if (movingNodes.isEmpty()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "所选节点均已位于目标目录下，无需移动");
        }
        return movingNodes;
    }

    private Set<Long> validateActiveAncestorChain(
        VirtualNode startNode,
        Map<Long, VirtualNode> lockedById,
        String brokenMessage
    ) {
        Set<Long> strictAncestors = HashSet.newHashSet(lockedById.size());
        Set<Long> visited = HashSet.newHashSet(lockedById.size());
        visited.add(startNode.getId());
        Long parentId = startNode.getParentId();
        int steps = 0;

        while (true) {
            if (parentId == null || parentId < VfsPathSupport.ROOT_PARENT_ID) {
                throw new BusinessException(ErrorCode.NOT_FOUND, brokenMessage);
            }
            if (parentId == VfsPathSupport.ROOT_PARENT_ID) {
                return strictAncestors;
            }
            if (steps >= MAX_ANCESTOR_DEPTH || !visited.add(parentId)) {
                throw new BusinessException(ErrorCode.NOT_FOUND, brokenMessage);
            }
            VirtualNode ancestor = lockedById.get(parentId);
            if (ancestor == null
                || ancestor.getStatus() != VirtualNodeStatus.ACTIVE
                || ancestor.getNodeType() != VirtualNodeType.DIR) {
                throw new BusinessException(ErrorCode.NOT_FOUND, brokenMessage);
            }
            strictAncestors.add(parentId);
            parentId = ancestor.getParentId();
            steps++;
        }
    }

    private String resolveParentPath(Long parentId, Map<Long, VirtualNode> lockedById) {
        if (Objects.equals(parentId, VfsPathSupport.ROOT_PARENT_ID)) {
            return VfsPathSupport.ROOT_PATH;
        }
        VirtualNode parent = lockedById.get(parentId);
        if (parent == null || parent.getStatus() != VirtualNodeStatus.ACTIVE) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "父目录不存在或已失效");
        }
        return parent.getLogicalPath();
    }

    private List<Long> collectDirectoryIds(List<VirtualNode> nodes) {
        List<Long> dirIds = new ArrayList<>(nodes.size());
        for (VirtualNode node : nodes) {
            if (node.getNodeType() == VirtualNodeType.DIR) {
                dirIds.add(node.getId());
            }
        }
        return dirIds;
    }

    private void verifyLockedDescendantsComplete(List<Long> rootDirIds, Map<Long, VirtualNode> lockedById) {
        List<Long> descendantIds = virtualNodeMapper.selectActiveDescendantIds(rootDirIds);
        if (descendantIds == null || descendantIds.isEmpty()) {
            return;
        }
        for (Long descendantId : descendantIds) {
            VirtualNode locked = lockedById.get(descendantId);
            if (locked == null || locked.getStatus() != VirtualNodeStatus.ACTIVE) {
                throw new BusinessException(ErrorCode.CONFLICT, "目录正在被并发修改，请稍后重试");
            }
        }
    }

    private void validateMoveNameConflicts(List<VirtualNode> movingNodes, long targetParentId) {
        Set<String> batchNames = HashSet.newHashSet(movingNodes.size());
        for (VirtualNode node : movingNodes) {
            if (!batchNames.add(node.getName())) {
                throw new BusinessException(ErrorCode.CONFLICT, "待移动节点中存在同名冲突: " + node.getName());
            }
        }
        List<String> existingNames = virtualNodeMapper.selectActiveNamesByParentId(targetParentId);
        if (existingNames == null || existingNames.isEmpty()) {
            return;
        }
        Set<String> existingNameSet = new HashSet<>(existingNames);
        for (VirtualNode node : movingNodes) {
            if (existingNameSet.contains(node.getName())) {
                throw new BusinessException(ErrorCode.CONFLICT, "目标目录下已存在同名节点: " + node.getName());
            }
        }
    }

    private List<DescendantPathUpdate> computeDescendantUpdates(
        List<RootPathPlan> rootPlans,
        Map<Long, VirtualNode> lockedById
    ) {
        Map<Long, List<VirtualNode>> childrenByParent = buildActiveChildrenIndex(lockedById);
        List<DescendantPathUpdate> updates = new ArrayList<>();
        Set<Long> visited = HashSet.newHashSet(lockedById.size());
        Deque<PathCursor> queue = new ArrayDeque<>();

        for (RootPathPlan plan : rootPlans) {
            Long rootId = plan.node().getId();
            if (visited.add(rootId)) {
                queue.add(new PathCursor(rootId, plan.newLogicalPath(), 0));
            }
        }

        while (!queue.isEmpty()) {
            PathCursor current = queue.poll();
            List<VirtualNode> children = childrenByParent.get(current.nodeId());
            if (children == null || children.isEmpty()) {
                continue;
            }
            for (VirtualNode child : children) {
                Long childId = child.getId();
                if (!visited.add(childId)) {
                    throw new BusinessException(ErrorCode.CONFLICT, "目录结构异常，检测到循环引用");
                }
                if (current.depth() >= MAX_ANCESTOR_DEPTH) {
                    throw new BusinessException(ErrorCode.BAD_REQUEST, "目录层级超出最大允许深度");
                }
                String childNewPath = VfsPathSupport.joinLogicalPath(current.logicalPath(), child.getName());
                updates.add(new DescendantPathUpdate(childId, childNewPath));
                if (child.getNodeType() == VirtualNodeType.DIR) {
                    queue.add(new PathCursor(childId, childNewPath, current.depth() + 1));
                }
            }
        }
        return updates;
    }

    private Map<Long, List<VirtualNode>> buildActiveChildrenIndex(Map<Long, VirtualNode> lockedById) {
        Map<Long, List<VirtualNode>> index = HashMap.newHashMap(lockedById.size());
        for (VirtualNode node : lockedById.values()) {
            if (node == null || node.getStatus() != VirtualNodeStatus.ACTIVE || node.getParentId() == null) {
                continue;
            }
            index.computeIfAbsent(node.getParentId(), key -> new ArrayList<>()).add(node);
        }
        return index;
    }

    private void applyLocationUpdate(
        Long nodeId,
        Long parentId,
        String name,
        String logicalPath,
        Instant now,
        String conflictName
    ) {
        try {
            int affected = virtualNodeMapper.updateLocationAndPath(nodeId, parentId, name, logicalPath, now);
            if (affected != SINGLE_AFFECTED_ROW) {
                throw new BusinessException(ErrorCode.CONFLICT, "节点状态已被并发修改，请刷新后重试");
            }
        } catch (DataIntegrityViolationException ex) {
            if (SqlStateUtils.isUniqueViolation(ex)) {
                throw new BusinessException(ErrorCode.CONFLICT, "目标目录下已存在同名节点: " + conflictName);
            }
            throw ex;
        }
    }

    private void applyDescendantPathUpdates(List<DescendantPathUpdate> descendantUpdates, Instant now) {
        for (DescendantPathUpdate update : descendantUpdates) {
            int affected = virtualNodeMapper.updateLogicalPath(update.nodeId(), update.newLogicalPath(), now);
            if (affected != SINGLE_AFFECTED_ROW) {
                throw new BusinessException(ErrorCode.CONFLICT, "后代节点状态已被并发修改，请刷新后重试");
            }
        }
    }

    private NodeStateSnapshot buildUpdatedSnapshot(
        VirtualNode original,
        Long newParentId,
        String newName,
        String newLogicalPath,
        Instant updatedAt
    ) {
        VirtualNode updated = copyUpdatedDirectoryState(original, newParentId, newName, newLogicalPath, updatedAt);
        return NodeStateSnapshot.from(updated);
    }

    private VfsNodeResponse buildUpdatedNodeResponse(
        VirtualNode original,
        Long newParentId,
        String newName,
        String newLogicalPath,
        Instant updatedAt
    ) {
        if (original.getNodeType() == VirtualNodeType.DIR) {
            return VfsNodeResponse.fromDirectory(
                copyUpdatedDirectoryState(original, newParentId, newName, newLogicalPath, updatedAt)
            );
        }
        VfsNodeProjection projection = virtualNodeMapper.selectActiveNodeWithMetaById(original.getId());
        if (projection == null) {
            throw new BusinessException(ErrorCode.CONFLICT, "节点状态已被并发修改，请刷新后重试");
        }
        return VfsNodeResponse.from(projection);
    }

    private VirtualNode copyUpdatedDirectoryState(
        VirtualNode original,
        Long newParentId,
        String newName,
        String newLogicalPath,
        Instant updatedAt
    ) {
        VirtualNode copy = new VirtualNode();
        copy.setId(original.getId());
        copy.setParentId(newParentId);
        copy.setNodeType(original.getNodeType());
        copy.setName(newName);
        copy.setLogicalPath(newLogicalPath);
        copy.setFileObjectId(original.getFileObjectId());
        copy.setStatus(original.getStatus());
        copy.setOriginalParentId(original.getOriginalParentId());
        copy.setDeletedAt(original.getDeletedAt());
        copy.setCreatedAt(original.getCreatedAt());
        copy.setUpdatedAt(updatedAt);
        return copy;
    }

    /**
     * 已校验的目标父目录上下文
     *
     * @param logicalPath 目标目录完整逻辑路径
     * @param chainIds    目标目录及全部活跃祖先目录 ID 集合（根目录为空集）
     */
    private record TargetDirectoryContext(String logicalPath, Set<Long> chainIds) {
    }

    /**
     * 顶层待更新节点及其目标完整路径
     *
     * @param node           原节点实体
     * @param newLogicalPath 计算后的新完整逻辑路径
     */
    private record RootPathPlan(VirtualNode node, String newLogicalPath) {
    }

    /**
     * 待级联更新路径的后代节点记录
     *
     * @param nodeId         后代节点主键 ID
     * @param newLogicalPath 新完整逻辑路径
     */
    private record DescendantPathUpdate(Long nodeId, String newLogicalPath) {
    }

    /**
     * 子树 BFS 路径传播游标
     *
     * @param nodeId      当前目录节点 ID
     * @param logicalPath 当前目录新完整路径
     * @param depth       相对根变更节点的深度
     */
    private record PathCursor(Long nodeId, String logicalPath, int depth) {
    }
}
