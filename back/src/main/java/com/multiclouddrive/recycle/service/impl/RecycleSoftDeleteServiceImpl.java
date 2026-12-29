package com.multiclouddrive.recycle.service.impl;

import com.multiclouddrive.common.api.ErrorCode;
import com.multiclouddrive.common.exception.BusinessException;
import com.multiclouddrive.recycle.dto.RecycleSoftDeleteRequest;
import com.multiclouddrive.recycle.dto.RecycleSoftDeleteResponse;
import com.multiclouddrive.recycle.service.RecycleSoftDeleteService;
import com.multiclouddrive.snapshot.model.NodeStateSnapshot;
import com.multiclouddrive.snapshot.model.OperationType;
import com.multiclouddrive.snapshot.service.OperationSnapshotRecorder;
import com.multiclouddrive.snapshot.service.OperationSnapshotRecorder.NodeChange;
import com.multiclouddrive.vfs.entity.VirtualNode;
import com.multiclouddrive.vfs.mapper.VirtualNodeMapper;
import com.multiclouddrive.vfs.model.VirtualNodeStatus;
import com.multiclouddrive.vfs.model.VirtualNodeType;
import com.multiclouddrive.vfs.support.VfsPathSupport;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 虚拟回收站批量软删除服务实现
 * <br>
 * 顶层软删除节点将 {@code parent_id} 置为 {@code 0} 挂入虚拟回收站根视图；
 * 随目录级联软删除的 {@code ACTIVE} 后代保留内部 {@code parent_id} 不变，严格隔离历史已回收子节点。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RecycleSoftDeleteServiceImpl implements RecycleSoftDeleteService {

    /**
     * 祖先链与子树遍历最大深度上限（与数据库递归 CTE 上限对齐）
     */
    private static final int MAX_ANCESTOR_DEPTH = 1024;

    /**
     * 单条状态更新预期受影响行数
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
    public RecycleSoftDeleteResponse softDelete(RecycleSoftDeleteRequest request) {
        if (request == null) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "软删除参数不能为空");
        }
        return softDeleteNodes(request.nodeIds(), OperationType.SOFT_DELETE);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public RecycleSoftDeleteResponse softDeleteNodes(List<Long> nodeIds, OperationType operationType) {
        validateOperationType(operationType);
        List<Long> uniqueNodeIds = validateAndDeduplicateNodeIds(nodeIds);
        Set<Long> uniqueNodeIdSet = new LinkedHashSet<>(uniqueNodeIds);

        Map<Long, VirtualNode> lockedById = lockNodesAsMap(uniqueNodeIds);
        List<VirtualNode> topLevelNodes = resolveTopLevelNodes(uniqueNodeIds, uniqueNodeIdSet, lockedById);
        List<VirtualNode> cascadedDescendants = collectAndVerifyActiveDescendants(topLevelNodes, lockedById);

        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        List<NodeChange> snapshotChanges = new ArrayList<>(topLevelNodes.size());
        for (VirtualNode node : topLevelNodes) {
            Long originalParentId = node.getParentId();
            applyMarkRecycled(node.getId(), VfsPathSupport.ROOT_PARENT_ID, originalParentId, now,
                "节点状态已被并发修改，请刷新后重试");
            NodeStateSnapshot beforeState = NodeStateSnapshot.from(node);
            NodeStateSnapshot afterState = new NodeStateSnapshot(
                node.getNodeType(),
                VfsPathSupport.ROOT_PARENT_ID,
                node.getName(),
                node.getLogicalPath(),
                VirtualNodeStatus.RECYCLED,
                originalParentId,
                now
            );
            snapshotChanges.add(new NodeChange(node.getId(), beforeState, afterState));
        }

        for (VirtualNode descendant : cascadedDescendants) {
            Long currentParentId = descendant.getParentId();
            applyMarkRecycled(descendant.getId(), currentParentId, currentParentId, now,
                "后代节点状态已被并发修改，请刷新后重试");
        }

        String batchId = operationSnapshotRecorder.recordBatch(operationType, snapshotChanges);
        log.info("批量软删除成功: batchId={}, opType={}, affected={}, cascaded={}",
            batchId, operationType, topLevelNodes.size(), cascadedDescendants.size());
        return new RecycleSoftDeleteResponse(batchId, topLevelNodes.size(), cascadedDescendants.size());
    }

    private void validateOperationType(OperationType operationType) {
        if (operationType != OperationType.SOFT_DELETE && operationType != OperationType.DEDUP_CLEAN) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "软删除仅支持 SOFT_DELETE 或 DEDUP_CLEAN 操作类型");
        }
    }

    private List<Long> validateAndDeduplicateNodeIds(List<Long> rawIds) {
        if (rawIds == null || rawIds.isEmpty()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "待删除节点列表不能为空");
        }
        if (rawIds.size() > RecycleSoftDeleteRequest.MAX_BATCH_DELETE_SIZE) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "单次批量软删除节点数不能超过 200");
        }
        Set<Long> dedup = LinkedHashSet.newLinkedHashSet(rawIds.size());
        for (Long id : rawIds) {
            VfsPathSupport.validateNodeId(id);
            dedup.add(id);
        }
        return new ArrayList<>(dedup);
    }

    private Map<Long, VirtualNode> lockNodesAsMap(List<Long> uniqueNodeIds) {
        List<VirtualNode> locked = virtualNodeMapper.selectSubtreeAndAncestorsForUpdate(uniqueNodeIds, uniqueNodeIds);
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

    private List<VirtualNode> resolveTopLevelNodes(
        List<Long> uniqueNodeIds,
        Set<Long> uniqueNodeIdSet,
        Map<Long, VirtualNode> lockedById
    ) {
        List<VirtualNode> topLevelNodes = new ArrayList<>(uniqueNodeIds.size());
        for (Long nodeId : uniqueNodeIds) {
            VirtualNode node = requireActiveNode(lockedById.get(nodeId), "待删除节点不存在或已失效");
            Set<Long> strictAncestors = validateActiveAncestorChain(node, lockedById);
            boolean coveredByAncestor = false;
            for (Long ancestorId : strictAncestors) {
                if (uniqueNodeIdSet.contains(ancestorId)) {
                    coveredByAncestor = true;
                    break;
                }
            }
            if (!coveredByAncestor) {
                topLevelNodes.add(node);
            }
        }
        return topLevelNodes;
    }

    private VirtualNode requireActiveNode(VirtualNode node, String notFoundMessage) {
        if (node == null || node.getStatus() != VirtualNodeStatus.ACTIVE) {
            throw new BusinessException(ErrorCode.NOT_FOUND, notFoundMessage);
        }
        return node;
    }

    private Set<Long> validateActiveAncestorChain(VirtualNode startNode, Map<Long, VirtualNode> lockedById) {
        Set<Long> strictAncestors = HashSet.newHashSet(lockedById.size());
        Set<Long> visited = HashSet.newHashSet(lockedById.size());
        visited.add(startNode.getId());
        Long parentId = startNode.getParentId();
        int steps = 0;

        while (true) {
            if (parentId == null || parentId < VfsPathSupport.ROOT_PARENT_ID) {
                throw new BusinessException(ErrorCode.NOT_FOUND, "待删除节点或其上级目录已失效");
            }
            if (parentId == VfsPathSupport.ROOT_PARENT_ID) {
                return strictAncestors;
            }
            if (steps >= MAX_ANCESTOR_DEPTH || !visited.add(parentId)) {
                throw new BusinessException(ErrorCode.NOT_FOUND, "待删除节点或其上级目录已失效");
            }
            VirtualNode ancestor = lockedById.get(parentId);
            if (ancestor == null
                || ancestor.getStatus() != VirtualNodeStatus.ACTIVE
                || ancestor.getNodeType() != VirtualNodeType.DIR) {
                throw new BusinessException(ErrorCode.NOT_FOUND, "待删除节点或其上级目录已失效");
            }
            strictAncestors.add(parentId);
            parentId = ancestor.getParentId();
            steps++;
        }
    }

    private List<VirtualNode> collectAndVerifyActiveDescendants(
        List<VirtualNode> topLevelNodes,
        Map<Long, VirtualNode> lockedById
    ) {
        List<Long> topLevelDirIds = new ArrayList<>(topLevelNodes.size());
        for (VirtualNode node : topLevelNodes) {
            if (node.getNodeType() == VirtualNodeType.DIR) {
                topLevelDirIds.add(node.getId());
            }
        }
        if (topLevelDirIds.isEmpty()) {
            return List.of();
        }

        Map<Long, List<VirtualNode>> childrenByParent = buildActiveChildrenIndex(lockedById);
        List<VirtualNode> descendants = new ArrayList<>();
        Set<Long> visited = HashSet.newHashSet(lockedById.size());
        Deque<DepthCursor> queue = new ArrayDeque<>(topLevelDirIds.size());
        for (Long dirId : topLevelDirIds) {
            if (visited.add(dirId)) {
                queue.add(new DepthCursor(dirId, 0));
            }
        }

        while (!queue.isEmpty()) {
            DepthCursor current = queue.poll();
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
                descendants.add(child);
                if (child.getNodeType() == VirtualNodeType.DIR) {
                    queue.add(new DepthCursor(childId, current.depth() + 1));
                }
            }
        }

        verifyLockedDescendantsComplete(topLevelDirIds, lockedById, visited);
        return descendants;
    }

    private Map<Long, List<VirtualNode>> buildActiveChildrenIndex(Map<Long, VirtualNode> lockedById) {
        Map<Long, List<VirtualNode>> index = HashMap.newHashMap(lockedById.size());
        for (VirtualNode node : lockedById.values()) {
            if (node == null || node.getStatus() != VirtualNodeStatus.ACTIVE || node.getParentId() == null) {
                continue;
            }
            index.computeIfAbsent(node.getParentId(), key -> new ArrayList<>()).add(node);
        }
        Comparator<VirtualNode> byId = Comparator.comparing(VirtualNode::getId);
        for (List<VirtualNode> children : index.values()) {
            children.sort(byId);
        }
        return index;
    }

    private void verifyLockedDescendantsComplete(
        List<Long> topLevelDirIds,
        Map<Long, VirtualNode> lockedById,
        Set<Long> visited
    ) {
        List<Long> descendantIds = virtualNodeMapper.selectActiveDescendantIds(topLevelDirIds);
        if (descendantIds == null || descendantIds.isEmpty()) {
            return;
        }
        for (Long descendantId : descendantIds) {
            VirtualNode locked = lockedById.get(descendantId);
            if (locked == null || locked.getStatus() != VirtualNodeStatus.ACTIVE || !visited.contains(descendantId)) {
                throw new BusinessException(ErrorCode.CONFLICT, "目录正在被并发修改，请稍后重试");
            }
        }
    }

    private void applyMarkRecycled(
        Long nodeId,
        Long recycledParentId,
        Long originalParentId,
        Instant now,
        String conflictMessage
    ) {
        int affected = virtualNodeMapper.markRecycled(nodeId, recycledParentId, originalParentId, now, now);
        if (affected != SINGLE_AFFECTED_ROW) {
            throw new BusinessException(ErrorCode.CONFLICT, conflictMessage);
        }
    }

    /**
     * 子树 BFS 遍历深度游标
     *
     * @param nodeId 当前目录节点 ID
     * @param depth  相对顶层软删除目录的深度
     */
    private record DepthCursor(Long nodeId, int depth) {
    }
}
