package com.multiclouddrive.recycle.service.impl;

import com.multiclouddrive.common.api.ErrorCode;
import com.multiclouddrive.common.exception.BusinessException;
import com.multiclouddrive.common.exception.SqlStateUtils;
import com.multiclouddrive.recycle.dto.RecycleRestoreRequest;
import com.multiclouddrive.recycle.dto.RecycleRestoreResponse;
import com.multiclouddrive.recycle.dto.RecycleRestoreResponse.RestoredItem;
import com.multiclouddrive.recycle.service.RecycleRestoreService;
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
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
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
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 虚拟回收站批量还原服务实现
 * <br>
 * 仅允许顶层回收节点（{@code parent_id = 0}）直接还原；原父目录失效时自动回退根目录 {@code /}，
 * 并按目标父目录实时路径级联重算全子树 {@code logical_path}。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RecycleRestoreServiceImpl implements RecycleRestoreService {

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

    /**
     * Spring 应用事件发布器，用于同事务解耦通知查重等下游模块复位成员状态
     */
    private final ApplicationEventPublisher applicationEventPublisher;

    @Override
    @Transactional(rollbackFor = Exception.class)
    public RecycleRestoreResponse restore(RecycleRestoreRequest request) {
        if (request == null) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "还原参数不能为空");
        }
        List<Long> uniqueNodeIds = validateAndDeduplicateNodeIds(request.nodeIds());
        Long explicitTargetParentId = request.targetParentId();
        if (explicitTargetParentId != null) {
            VfsPathSupport.validateParentId(explicitTargetParentId);
        }

        Map<Long, VirtualNode> lockedById = lockNodesAsMap(uniqueNodeIds, explicitTargetParentId);
        TargetDir explicitTarget = explicitTargetParentId != null
            ? resolveExplicitTargetDirectory(explicitTargetParentId, lockedById)
            : null;

        List<RestorePlan> topPlans = buildTopLevelPlans(uniqueNodeIds, explicitTarget, lockedById);
        List<DescendantUpdate> descendantUpdates = computeDescendantUpdates(topPlans, lockedById);
        verifyLockedRecycledDescendantsComplete(topPlans, lockedById);
        validateNameConflicts(topPlans);

        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        List<NodeChange> snapshotChanges = new ArrayList<>(topPlans.size());
        List<RestoredItem> items = new ArrayList<>(topPlans.size());
        int fallbackCount = 0;
        for (RestorePlan plan : topPlans) {
            VirtualNode node = plan.node();
            applyMarkRestored(node.getId(), plan.destParentId(), plan.newLogicalPath(), now, node.getName());
            NodeStateSnapshot beforeState = NodeStateSnapshot.from(node);
            NodeStateSnapshot afterState = new NodeStateSnapshot(
                node.getNodeType(),
                plan.destParentId(),
                node.getName(),
                plan.newLogicalPath(),
                VirtualNodeStatus.ACTIVE,
                null,
                null
            );
            snapshotChanges.add(new NodeChange(node.getId(), beforeState, afterState));
            items.add(new RestoredItem(
                node.getId(), node.getNodeType(), node.getName(),
                plan.destParentId(), plan.newLogicalPath(), plan.fallbackToRoot()
            ));
            if (plan.fallbackToRoot()) {
                fallbackCount++;
            }
        }

        for (DescendantUpdate update : descendantUpdates) {
            applyMarkRestored(update.nodeId(), update.parentId(), update.newLogicalPath(), now, update.name());
        }

        String batchId = operationSnapshotRecorder.recordBatch(OperationType.RESTORE, snapshotChanges);
        publishRestoredFileEvents(topPlans, descendantUpdates, lockedById);
        log.info("批量还原回收站节点成功: batchId={}, restored={}, cascaded={}, fallbackToRoot={}",
            batchId, topPlans.size(), descendantUpdates.size(), fallbackCount);
        return new RecycleRestoreResponse(batchId, topPlans.size(), descendantUpdates.size(), fallbackCount, items);
    }

    private void publishRestoredFileEvents(
        List<RestorePlan> topPlans,
        List<DescendantUpdate> descendantUpdates,
        Map<Long, VirtualNode> lockedById
    ) {
        List<Long> restoredFileNodeIds = new ArrayList<>(topPlans.size() + descendantUpdates.size());
        for (RestorePlan plan : topPlans) {
            if (plan.node().getNodeType() == VirtualNodeType.FILE && plan.node().getId() != null) {
                restoredFileNodeIds.add(plan.node().getId());
            }
        }
        for (DescendantUpdate update : descendantUpdates) {
            VirtualNode node = lockedById.get(update.nodeId());
            if (node != null && node.getNodeType() == VirtualNodeType.FILE && update.nodeId() != null) {
                restoredFileNodeIds.add(update.nodeId());
            }
        }
        if (!restoredFileNodeIds.isEmpty()) {
            applicationEventPublisher.publishEvent(
                new RecycleRestoreService.NodesRestoredEvent(List.copyOf(restoredFileNodeIds))
            );
        }
    }

    private List<Long> validateAndDeduplicateNodeIds(List<Long> rawIds) {
        if (rawIds == null || rawIds.isEmpty()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "待还原节点列表不能为空");
        }
        if (rawIds.size() > RecycleRestoreRequest.MAX_BATCH_RESTORE_SIZE) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "单次批量还原节点数不能超过 200");
        }
        Set<Long> dedup = LinkedHashSet.newLinkedHashSet(rawIds.size());
        for (Long id : rawIds) {
            VfsPathSupport.validateNodeId(id);
            dedup.add(id);
        }
        return new ArrayList<>(dedup);
    }

    private Map<Long, VirtualNode> lockNodesAsMap(List<Long> uniqueNodeIds, Long targetParentId) {
        List<VirtualNode> locked = virtualNodeMapper.selectRecycledSubtreesForUpdate(uniqueNodeIds, targetParentId);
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

    private TargetDir resolveExplicitTargetDirectory(long targetParentId, Map<Long, VirtualNode> lockedById) {
        if (targetParentId == VfsPathSupport.ROOT_PARENT_ID) {
            return new TargetDir(VfsPathSupport.ROOT_PARENT_ID, VfsPathSupport.ROOT_PATH);
        }
        VirtualNode target = lockedById.get(targetParentId);
        if (target == null || target.getStatus() != VirtualNodeStatus.ACTIVE) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "目标还原目录不存在或已失效");
        }
        if (target.getNodeType() != VirtualNodeType.DIR) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "目标还原节点必须是目录");
        }
        if (!isReachableActiveDirectory(targetParentId, lockedById)) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "目标还原目录或其上级目录已失效");
        }
        return new TargetDir(target.getId(), target.getLogicalPath());
    }

    private List<RestorePlan> buildTopLevelPlans(
        List<Long> uniqueNodeIds,
        TargetDir explicitTarget,
        Map<Long, VirtualNode> lockedById
    ) {
        List<RestorePlan> plans = new ArrayList<>(uniqueNodeIds.size());
        for (Long nodeId : uniqueNodeIds) {
            VirtualNode node = lockedById.get(nodeId);
            if (node == null || node.getStatus() != VirtualNodeStatus.RECYCLED) {
                throw new BusinessException(ErrorCode.NOT_FOUND, "待还原节点不存在或不在回收站中");
            }
            if (!Objects.equals(node.getParentId(), VfsPathSupport.ROOT_PARENT_ID)) {
                throw new BusinessException(ErrorCode.BAD_REQUEST, "仅支持直接还原回收站顶层条目: " + node.getName());
            }
            long destParentId;
            String destParentPath;
            boolean fallbackToRoot = false;
            if (explicitTarget != null) {
                destParentId = explicitTarget.parentId();
                destParentPath = explicitTarget.logicalPath();
            } else {
                Long originalParentId = node.getOriginalParentId();
                if (originalParentId == null || originalParentId == VfsPathSupport.ROOT_PARENT_ID) {
                    destParentId = VfsPathSupport.ROOT_PARENT_ID;
                    destParentPath = VfsPathSupport.ROOT_PATH;
                } else if (originalParentId > VfsPathSupport.ROOT_PARENT_ID
                    && isReachableActiveDirectory(originalParentId, lockedById)) {
                    destParentId = originalParentId;
                    destParentPath = lockedById.get(originalParentId).getLogicalPath();
                } else {
                    destParentId = VfsPathSupport.ROOT_PARENT_ID;
                    destParentPath = VfsPathSupport.ROOT_PATH;
                    fallbackToRoot = true;
                }
            }
            String newPath = VfsPathSupport.joinLogicalPath(destParentPath, node.getName());
            plans.add(new RestorePlan(node, destParentId, newPath, fallbackToRoot));
        }
        return plans;
    }

    private boolean isReachableActiveDirectory(long dirId, Map<Long, VirtualNode> lockedById) {
        Set<Long> visited = HashSet.newHashSet(lockedById.size());
        Long cursorId = dirId;
        int steps = 0;
        while (true) {
            if (cursorId == null || cursorId < VfsPathSupport.ROOT_PARENT_ID) {
                return false;
            }
            if (cursorId == VfsPathSupport.ROOT_PARENT_ID) {
                return true;
            }
            if (steps >= MAX_ANCESTOR_DEPTH || !visited.add(cursorId)) {
                return false;
            }
            VirtualNode node = lockedById.get(cursorId);
            if (node == null) {
                VirtualNode live = virtualNodeMapper.selectById(cursorId);
                if (live != null
                    && live.getStatus() == VirtualNodeStatus.ACTIVE
                    && live.getNodeType() == VirtualNodeType.DIR) {
                    throw new BusinessException(ErrorCode.CONFLICT, "目标父目录结构已发生并发变更，请重试");
                }
                return false;
            }
            if (node.getStatus() != VirtualNodeStatus.ACTIVE
                || node.getNodeType() != VirtualNodeType.DIR) {
                return false;
            }
            cursorId = node.getParentId();
            steps++;
        }
    }

    private List<DescendantUpdate> computeDescendantUpdates(
        List<RestorePlan> topPlans,
        Map<Long, VirtualNode> lockedById
    ) {
        Map<Long, List<VirtualNode>> childrenByParent = buildRecycledChildrenIndex(lockedById);
        List<DescendantUpdate> updates = new ArrayList<>();
        Set<Long> visited = HashSet.newHashSet(lockedById.size());
        Deque<PathCursor> queue = new ArrayDeque<>();

        for (RestorePlan plan : topPlans) {
            VirtualNode node = plan.node();
            if (node.getNodeType() == VirtualNodeType.DIR && visited.add(node.getId())) {
                queue.add(new PathCursor(node.getId(), plan.newLogicalPath(), 0));
            }
        }
        while (!queue.isEmpty()) {
            PathCursor current = queue.poll();
            List<VirtualNode> children = childrenByParent.get(current.nodeId());
            if (children == null || children.isEmpty()) {
                continue;
            }
            for (VirtualNode child : children) {
                if (!visited.add(child.getId())) {
                    throw new BusinessException(ErrorCode.CONFLICT, "回收站目录结构异常，检测到循环引用");
                }
                if (current.depth() >= MAX_ANCESTOR_DEPTH) {
                    throw new BusinessException(ErrorCode.BAD_REQUEST, "目录层级超出最大允许深度");
                }
                String childNewPath = VfsPathSupport.joinLogicalPath(current.logicalPath(), child.getName());
                updates.add(new DescendantUpdate(child.getId(), child.getParentId(), child.getName(), childNewPath));
                if (child.getNodeType() == VirtualNodeType.DIR) {
                    queue.add(new PathCursor(child.getId(), childNewPath, current.depth() + 1));
                }
            }
        }
        return updates;
    }

    private Map<Long, List<VirtualNode>> buildRecycledChildrenIndex(Map<Long, VirtualNode> lockedById) {
        Map<Long, List<VirtualNode>> index = HashMap.newHashMap(lockedById.size());
        for (VirtualNode node : lockedById.values()) {
            if (node == null || node.getStatus() != VirtualNodeStatus.RECYCLED || node.getParentId() == null) {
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

    private void verifyLockedRecycledDescendantsComplete(
        List<RestorePlan> topPlans,
        Map<Long, VirtualNode> lockedById
    ) {
        List<Long> topDirIds = new ArrayList<>(topPlans.size());
        for (RestorePlan plan : topPlans) {
            if (plan.node().getNodeType() == VirtualNodeType.DIR) {
                topDirIds.add(plan.node().getId());
            }
        }
        if (topDirIds.isEmpty()) {
            return;
        }
        List<Long> descendantIds = virtualNodeMapper.selectRecycledDescendantIds(topDirIds);
        if (descendantIds == null || descendantIds.isEmpty()) {
            return;
        }
        for (Long id : descendantIds) {
            VirtualNode locked = lockedById.get(id);
            if (locked == null || locked.getStatus() != VirtualNodeStatus.RECYCLED) {
                throw new BusinessException(ErrorCode.CONFLICT, "回收站目录内容已发生并发变更，请刷新后重试");
            }
        }
    }

    private void validateNameConflicts(List<RestorePlan> topPlans) {
        Map<Long, Set<String>> batchNamesByParent = LinkedHashMap.newLinkedHashMap(topPlans.size());
        for (RestorePlan plan : topPlans) {
            Set<String> names = batchNamesByParent.computeIfAbsent(plan.destParentId(), k -> new HashSet<>());
            if (!names.add(plan.node().getName())) {
                throw new BusinessException(ErrorCode.CONFLICT, "还原批次中存在同名冲突: " + plan.node().getName());
            }
        }
        for (Map.Entry<Long, Set<String>> entry : batchNamesByParent.entrySet()) {
            List<String> existing = virtualNodeMapper.selectActiveNamesByParentId(entry.getKey());
            if (existing == null || existing.isEmpty()) {
                continue;
            }
            Set<String> existingSet = new HashSet<>(existing);
            for (String candidate : entry.getValue()) {
                if (existingSet.contains(candidate)) {
                    throw new BusinessException(ErrorCode.CONFLICT, "目标目录下已存在同名节点: " + candidate);
                }
            }
        }
    }

    private void applyMarkRestored(Long nodeId, Long parentId, String logicalPath, Instant now, String name) {
        try {
            int affected = virtualNodeMapper.markRestored(nodeId, parentId, logicalPath, now);
            if (affected != SINGLE_AFFECTED_ROW) {
                throw new BusinessException(ErrorCode.CONFLICT, "节点状态已被并发修改，请刷新后重试");
            }
        } catch (DataIntegrityViolationException ex) {
            if (SqlStateUtils.isUniqueViolation(ex)) {
                throw new BusinessException(ErrorCode.CONFLICT, "目标目录下已存在同名节点: " + name);
            }
            throw ex;
        }
    }

    /**
     * 已校验的目标父目录上下文
     *
     * @param parentId    目标父目录 ID
     * @param logicalPath 目标父目录完整逻辑路径
     */
    private record TargetDir(long parentId, String logicalPath) {
    }

    /**
     * 顶层节点还原计划
     *
     * @param node           原回收节点实体
     * @param destParentId   实际还原父目录 ID
     * @param newLogicalPath 实际还原完整逻辑路径
     * @param fallbackToRoot 是否因原父目录失效回退根目录
     */
    private record RestorePlan(VirtualNode node, long destParentId, String newLogicalPath, boolean fallbackToRoot) {
    }

    /**
     * 级联后代还原路径更新项
     *
     * @param nodeId         后代节点主键 ID
     * @param parentId       后代原内部父节点 ID
     * @param name           后代节点名称
     * @param newLogicalPath 重算后的完整逻辑路径
     */
    private record DescendantUpdate(Long nodeId, Long parentId, String name, String newLogicalPath) {
    }

    /**
     * 子树 BFS 路径传播游标
     *
     * @param nodeId      当前目录节点 ID
     * @param logicalPath 当前目录新完整路径
     * @param depth       相对顶层还原目录的深度
     */
    private record PathCursor(Long nodeId, String logicalPath, int depth) {
    }
}
