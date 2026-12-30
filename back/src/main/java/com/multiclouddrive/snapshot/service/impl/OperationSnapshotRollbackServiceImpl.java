package com.multiclouddrive.snapshot.service.impl;

import com.multiclouddrive.common.api.ErrorCode;
import com.multiclouddrive.common.exception.BusinessException;
import com.multiclouddrive.common.exception.SqlStateUtils;
import com.multiclouddrive.dedup.mapper.DedupGroupItemMapper;
import com.multiclouddrive.dedup.model.DedupItemActionStatus;
import com.multiclouddrive.snapshot.dto.SnapshotRollbackResponse;
import com.multiclouddrive.snapshot.entity.OperationSnapshot;
import com.multiclouddrive.snapshot.mapper.OperationSnapshotMapper;
import com.multiclouddrive.snapshot.model.NodeLatestSnapshotProjection;
import com.multiclouddrive.snapshot.model.NodeStateSnapshot;
import com.multiclouddrive.snapshot.model.OperationType;
import com.multiclouddrive.snapshot.model.SnapshotStatus;
import com.multiclouddrive.snapshot.service.OperationSnapshotRollbackService;
import com.multiclouddrive.vfs.entity.VirtualNode;
import com.multiclouddrive.vfs.mapper.VirtualNodeMapper;
import com.multiclouddrive.vfs.model.VirtualNodeStatus;
import com.multiclouddrive.vfs.model.VirtualNodeType;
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
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 操作快照批次一键事务回滚服务实现
 * <br>
 * 严格遵循全局锁序 {@code operation_snapshot -> virtual_node -> dedup_group_item}（同表按 {@code id ASC}）；
 * 支持全部 5 类操作（{@code RENAME}、{@code MOVE}、{@code SOFT_DELETE}、{@code DEDUP_CLEAN}、{@code RESTORE}）
 * 的一致性校验与原子级联回滚。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OperationSnapshotRollbackServiceImpl implements OperationSnapshotRollbackService {

    /**
     * 祖先链与子树 BFS 最大深度上限（与数据库递归 CTE 对齐）
     */
    private static final int MAX_ANCESTOR_DEPTH = 1024;

    /**
     * 单行更新预期受影响行数
     */
    private static final int SINGLE_AFFECTED_ROW = 1;

    /**
     * 回滚批次内重名检测联合键分隔符
     */
    private static final String BATCH_KEY_SEPARATOR = "\0";

    /**
     * 批次不存在提示
     */
    private static final String MSG_BATCH_NOT_FOUND = "操作快照批次不存在";

    /**
     * 批次已回滚提示
     */
    private static final String MSG_ALREADY_ROLLED_BACK = "该操作批次已回滚";

    /**
     * 批次数据异常提示
     */
    private static final String MSG_INVALID_BATCH = "操作快照批次数据异常，无法回滚";

    /**
     * 含已销毁节点提示
     */
    private static final String MSG_NODE_PURGED = "批次内包含已彻底销毁的节点，无法回滚";

    /**
     * 存在更新的已提交快照提示
     */
    private static final String MSG_NEWER_SNAPSHOT = "批次内节点存在更新的已提交操作，请先回滚较新批次";

    /**
     * 当前状态与快照变更后状态不一致提示
     */
    private static final String MSG_STATE_MISMATCH = "节点当前状态与快照变更后状态不一致，无法直接回滚";

    /**
     * 并发修改提示
     */
    private static final String MSG_CONCURRENT_MODIFIED = "目录或节点正在被并发修改，请刷新后重试";

    /**
     * 已还原目录存在新增或变更的活跃子节点提示
     */
    private static final String MSG_RESTORED_DIR_MODIFIED = "已还原目录内存在新增或变更的活跃子节点，请先处理后再回滚";

    /**
     * 操作快照表 Mapper
     */
    private final OperationSnapshotMapper operationSnapshotMapper;

    /**
     * 虚拟节点表 Mapper
     */
    private final VirtualNodeMapper virtualNodeMapper;

    /**
     * 冗余簇成员表 Mapper，供 {@code DEDUP_CLEAN} 回滚时复位处置状态
     */
    private final DedupGroupItemMapper dedupGroupItemMapper;

    @Override
    @Transactional(rollbackFor = Exception.class)
    public SnapshotRollbackResponse rollbackBatch(String batchId) {
        if (batchId == null || batchId.isBlank()) {
            throw new BusinessException(ErrorCode.NOT_FOUND, MSG_BATCH_NOT_FOUND);
        }
        String trimmedBatchId = batchId.trim();
        List<OperationSnapshot> snapshots = operationSnapshotMapper.selectByBatchIdForUpdate(trimmedBatchId);
        if (snapshots == null || snapshots.isEmpty()) {
            throw new BusinessException(ErrorCode.NOT_FOUND, MSG_BATCH_NOT_FOUND);
        }

        OperationType opType = validateBatchHeader(snapshots);
        return switch (opType) {
            case RENAME -> rollbackRename(trimmedBatchId, snapshots);
            case MOVE -> rollbackMove(trimmedBatchId, snapshots);
            case SOFT_DELETE, DEDUP_CLEAN -> rollbackSoftDelete(trimmedBatchId, opType, snapshots);
            case RESTORE -> rollbackRestore(trimmedBatchId, snapshots);
        };
    }

    private OperationType validateBatchHeader(List<OperationSnapshot> snapshots) {
        OperationType opType = snapshots.get(0).getOpType();
        for (OperationSnapshot row : snapshots) {
            if (row.getStatus() == SnapshotStatus.ROLLED_BACK) {
                throw new BusinessException(ErrorCode.CONFLICT, MSG_ALREADY_ROLLED_BACK);
            }
            if (row.getOpType() == null || row.getOpType() != opType
                || row.getTargetNodeId() == null || row.getBeforeState() == null || row.getAfterState() == null) {
                throw new BusinessException(ErrorCode.CONFLICT, MSG_INVALID_BATCH);
            }
        }
        return opType;
    }

    private SnapshotRollbackResponse rollbackRename(String batchId, List<OperationSnapshot> snapshots) {
        Set<Long> seedIds = collectTargetNodeIds(snapshots);
        List<Long> dirIds = collectTargetDirIds(snapshots);
        Map<Long, VirtualNode> lockedById = lockNodesAsMap(seedIds, dirIds);
        validateCommonConsistency(snapshots, lockedById);
        if (!dirIds.isEmpty()) {
            verifyLockedActiveDescendantsComplete(dirIds, lockedById);
        }

        List<RollbackPlan> plans = new ArrayList<>(snapshots.size());
        Set<String> batchKeys = HashSet.newHashSet(snapshots.size());
        for (OperationSnapshot row : snapshots) {
            VirtualNode current = lockedById.get(row.getTargetNodeId());
            if (current.getStatus() != VirtualNodeStatus.ACTIVE) {
                throw new BusinessException(ErrorCode.CONFLICT, MSG_STATE_MISMATCH);
            }
            validateActiveAncestorChain(current, lockedById);
            String liveParentPath = resolveLiveParentPath(current.getParentId(), lockedById);
            String restoreName = VfsPathSupport.normalizeAndValidateName(row.getBeforeState().name());
            checkBatchAndDbNameConflict(current, current.getParentId(), restoreName, batchKeys);
            String newPath = VfsPathSupport.joinLogicalPath(liveParentPath, restoreName);
            plans.add(new RollbackPlan(current, current.getParentId(), restoreName, newPath));
        }

        return applyPlansAndFinish(batchId, OperationType.RENAME, snapshots.size(), plans, lockedById, 0);
    }

    private SnapshotRollbackResponse rollbackMove(String batchId, List<OperationSnapshot> snapshots) {
        Set<Long> seedIds = collectTargetNodeIds(snapshots);
        Set<Long> movingDirIds = new HashSet<>(collectTargetDirIds(snapshots));
        for (OperationSnapshot row : snapshots) {
            Long origParentId = row.getBeforeState().parentId();
            if (origParentId != null && origParentId > VfsPathSupport.ROOT_PARENT_ID) {
                seedIds.add(origParentId);
            }
        }
        Map<Long, VirtualNode> lockedById = lockNodesAsMap(seedIds, movingDirIds);
        validateCommonConsistency(snapshots, lockedById);
        if (!movingDirIds.isEmpty()) {
            verifyLockedActiveDescendantsComplete(movingDirIds, lockedById);
        }

        List<RollbackPlan> plans = new ArrayList<>(snapshots.size());
        Set<String> batchKeys = HashSet.newHashSet(snapshots.size());
        int fallbackCount = 0;
        for (OperationSnapshot row : snapshots) {
            VirtualNode current = lockedById.get(row.getTargetNodeId());
            if (current.getStatus() != VirtualNodeStatus.ACTIVE) {
                throw new BusinessException(ErrorCode.CONFLICT, MSG_STATE_MISMATCH);
            }
            validateActiveAncestorChain(current, lockedById);

            Long origParentId = row.getBeforeState().parentId();
            long destParentId = VfsPathSupport.ROOT_PARENT_ID;
            String destParentPath = VfsPathSupport.ROOT_PATH;
            if (origParentId != null && origParentId > VfsPathSupport.ROOT_PARENT_ID) {
                ResolvedDir resolved = resolveReachableActiveDirectory(origParentId, lockedById);
                if (resolved != null) {
                    if (current.getNodeType() == VirtualNodeType.DIR && resolved.chainIds().contains(current.getId())) {
                        throw new BusinessException(
                            ErrorCode.CONFLICT, "无法将目录回滚至自身或其子孙目录下: " + current.getName()
                        );
                    }
                    for (Long ancestorId : resolved.chainIds()) {
                        if (movingDirIds.contains(ancestorId)) {
                            throw new BusinessException(
                                ErrorCode.CONFLICT, "回滚目标父目录位于同批次移动目录的子树内，无法安全回滚"
                            );
                        }
                    }
                    destParentId = resolved.dirId();
                    destParentPath = resolved.logicalPath();
                } else {
                    fallbackCount++;
                }
            }

            checkBatchAndDbNameConflict(current, destParentId, current.getName(), batchKeys);
            String newPath = VfsPathSupport.joinLogicalPath(destParentPath, current.getName());
            plans.add(new RollbackPlan(current, destParentId, current.getName(), newPath));
        }

        return applyPlansAndFinish(batchId, OperationType.MOVE, snapshots.size(), plans, lockedById, fallbackCount);
    }

    private SnapshotRollbackResponse rollbackSoftDelete(
        String batchId,
        OperationType opType,
        List<OperationSnapshot> snapshots
    ) {
        Set<Long> targetIds = collectTargetNodeIds(snapshots);
        List<VirtualNode> locked = virtualNodeMapper.selectRecycledSubtreesForUpdate(targetIds, null);
        Map<Long, VirtualNode> lockedById = indexById(locked);
        validateCommonConsistency(snapshots, lockedById);
        List<Long> dirIds = collectTargetDirIds(snapshots);
        if (!dirIds.isEmpty()) {
            verifyLockedRecycledDescendantsComplete(dirIds, lockedById);
        }

        List<RollbackPlan> plans = new ArrayList<>(snapshots.size());
        Set<String> batchKeys = HashSet.newHashSet(snapshots.size());
        int fallbackCount = 0;
        for (OperationSnapshot row : snapshots) {
            VirtualNode current = lockedById.get(row.getTargetNodeId());
            if (current.getStatus() != VirtualNodeStatus.RECYCLED
                || !Objects.equals(current.getParentId(), VfsPathSupport.ROOT_PARENT_ID)) {
                throw new BusinessException(ErrorCode.CONFLICT, MSG_STATE_MISMATCH);
            }
            Long origParentId = row.getBeforeState().parentId();
            long destParentId = VfsPathSupport.ROOT_PARENT_ID;
            String destParentPath = VfsPathSupport.ROOT_PATH;
            if (origParentId != null && origParentId > VfsPathSupport.ROOT_PARENT_ID) {
                ResolvedDir resolved = resolveReachableActiveDirectory(origParentId, lockedById);
                if (resolved != null) {
                    destParentId = resolved.dirId();
                    destParentPath = resolved.logicalPath();
                } else {
                    fallbackCount++;
                }
            }
            String restoreName = VfsPathSupport.normalizeAndValidateName(row.getBeforeState().name());
            checkBatchAndDbNameConflict(current, destParentId, restoreName, batchKeys);
            String newPath = VfsPathSupport.joinLogicalPath(destParentPath, restoreName);
            plans.add(new RollbackPlan(current, destParentId, restoreName, newPath));
        }

        List<DescendantUpdate> descendants = computeDescendantUpdatesByStatus(
            plans, lockedById, VirtualNodeStatus.RECYCLED
        );
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        for (RollbackPlan plan : plans) {
            applyMarkRestored(plan.node().getId(), plan.destParentId(), plan.newLogicalPath(), now, plan.newName());
        }
        for (DescendantUpdate update : descendants) {
            applyMarkRestored(update.nodeId(), update.parentId(), update.newLogicalPath(), now, update.name());
        }
        int marked = operationSnapshotMapper.markBatchRolledBack(batchId, now);
        if (marked != snapshots.size()) {
            throw new BusinessException(ErrorCode.CONFLICT, MSG_CONCURRENT_MODIFIED);
        }
        if (opType == OperationType.DEDUP_CLEAN) {
            List<Long> resetItemIds = dedupGroupItemMapper.selectItemIdsToResetForUpdate(targetIds);
            if (resetItemIds != null && !resetItemIds.isEmpty()) {
                dedupGroupItemMapper.updateActionStatusByIds(resetItemIds, DedupItemActionStatus.PENDING);
                log.debug("回滚 DEDUP_CLEAN 批次已复位查重成员状态: batchId={}, resetCount={}",
                    batchId, resetItemIds.size());
            }
        }
        log.info("回滚软删除/查重清理快照批次成功: batchId={}, opType={}, restored={}, cascaded={}, fallbackToRoot={}",
            batchId, opType, plans.size(), descendants.size(), fallbackCount);
        return new SnapshotRollbackResponse(batchId, opType, plans.size(), descendants.size(), fallbackCount, now);
    }

    private SnapshotRollbackResponse rollbackRestore(String batchId, List<OperationSnapshot> snapshots) {
        Set<Long> targetIds = collectTargetNodeIds(snapshots);
        List<Long> dirIds = collectTargetDirIds(snapshots);
        Map<Long, VirtualNode> lockedById = lockNodesAsMap(targetIds, dirIds);
        validateCommonConsistency(snapshots, lockedById);
        if (!dirIds.isEmpty()) {
            verifyLockedActiveDescendantsComplete(dirIds, lockedById);
        }

        List<Long> restoreDirSnapshotIds = new ArrayList<>();
        for (OperationSnapshot row : snapshots) {
            VirtualNode current = lockedById.get(row.getTargetNodeId());
            if (current.getStatus() != VirtualNodeStatus.ACTIVE) {
                throw new BusinessException(ErrorCode.CONFLICT, MSG_STATE_MISMATCH);
            }
            validateActiveAncestorChain(current, lockedById);
            if (row.getAfterState().nodeType() == VirtualNodeType.DIR) {
                restoreDirSnapshotIds.add(row.getId());
            }
        }
        if (!restoreDirSnapshotIds.isEmpty()) {
            List<Long> blockedIds = operationSnapshotMapper.selectRestoreSnapshotIdsWithNewerChildren(restoreDirSnapshotIds);
            if (blockedIds != null && !blockedIds.isEmpty()) {
                throw new BusinessException(ErrorCode.CONFLICT, MSG_RESTORED_DIR_MODIFIED);
            }
        }

        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        List<RollbackPlan> plans = new ArrayList<>(snapshots.size());
        Map<Long, Instant> deletedAtByRoot = HashMap.newHashMap(snapshots.size());
        for (OperationSnapshot row : snapshots) {
            VirtualNode current = lockedById.get(row.getTargetNodeId());
            NodeStateSnapshot before = row.getBeforeState();
            String restorePath = before.logicalPath() != null && before.logicalPath().startsWith(VfsPathSupport.ROOT_PATH)
                ? before.logicalPath()
                : current.getLogicalPath();
            long origParentId = before.originalParentId() != null
                ? before.originalParentId()
                : VfsPathSupport.ROOT_PARENT_ID;
            Instant deletedAt = before.deletedAt() != null ? before.deletedAt() : now;
            deletedAtByRoot.put(current.getId(), deletedAt);
            applyMarkRecycledWithPath(current.getId(), VfsPathSupport.ROOT_PARENT_ID, restorePath, origParentId, deletedAt, now);
            plans.add(new RollbackPlan(current, VfsPathSupport.ROOT_PARENT_ID, current.getName(), restorePath));
        }

        int cascadedCount = 0;
        Map<Long, List<VirtualNode>> childrenByParent = HashMap.newHashMap(lockedById.size());
        for (VirtualNode n : lockedById.values()) {
            if (n != null && n.getStatus() == VirtualNodeStatus.ACTIVE && n.getParentId() != null) {
                childrenByParent.computeIfAbsent(n.getParentId(), k -> new ArrayList<>()).add(n);
            }
        }
        Comparator<VirtualNode> byId = Comparator.comparing(VirtualNode::getId);
        for (List<VirtualNode> children : childrenByParent.values()) {
            children.sort(byId);
        }
        Set<Long> visited = HashSet.newHashSet(lockedById.size());
        Deque<RestoreRecycleCursor> queue = new ArrayDeque<>();
        for (RollbackPlan plan : plans) {
            if (plan.node().getNodeType() == VirtualNodeType.DIR && visited.add(plan.node().getId())) {
                queue.add(new RestoreRecycleCursor(
                    plan.node().getId(), plan.newLogicalPath(), deletedAtByRoot.get(plan.node().getId()), 0
                ));
            }
        }
        while (!queue.isEmpty()) {
            RestoreRecycleCursor cursor = queue.poll();
            List<VirtualNode> children = childrenByParent.get(cursor.nodeId());
            if (children == null || children.isEmpty()) {
                continue;
            }
            for (VirtualNode child : children) {
                if (!visited.add(child.getId())) {
                    throw new BusinessException(ErrorCode.CONFLICT, "目录结构异常，检测到循环引用");
                }
                if (cursor.depth() >= MAX_ANCESTOR_DEPTH) {
                    throw new BusinessException(ErrorCode.BAD_REQUEST, "目录层级超出最大允许深度");
                }
                String childPath = VfsPathSupport.joinLogicalPath(cursor.logicalPath(), child.getName());
                applyMarkRecycledWithPath(
                    child.getId(), child.getParentId(), childPath, child.getParentId(), cursor.deletedAt(), now
                );
                cascadedCount++;
                if (child.getNodeType() == VirtualNodeType.DIR) {
                    queue.add(new RestoreRecycleCursor(child.getId(), childPath, cursor.deletedAt(), cursor.depth() + 1));
                }
            }
        }

        int marked = operationSnapshotMapper.markBatchRolledBack(batchId, now);
        if (marked != snapshots.size()) {
            throw new BusinessException(ErrorCode.CONFLICT, MSG_CONCURRENT_MODIFIED);
        }
        log.info("逆向回滚 RESTORE 快照批次成功: batchId={}, restored={}, cascaded={}",
            batchId, plans.size(), cascadedCount);
        return new SnapshotRollbackResponse(batchId, OperationType.RESTORE, plans.size(), cascadedCount, 0, now);
    }

    private void applyMarkRecycledWithPath(
        Long id,
        Long parentId,
        String logicalPath,
        Long originalParentId,
        Instant deletedAt,
        Instant updatedAt
    ) {
        int affected = virtualNodeMapper.markRecycledWithPath(
            id, parentId, logicalPath, originalParentId, deletedAt, updatedAt
        );
        if (affected != SINGLE_AFFECTED_ROW) {
            throw new BusinessException(ErrorCode.CONFLICT, MSG_CONCURRENT_MODIFIED);
        }
    }

    private void applyMarkRestored(Long id, Long parentId, String path, Instant now, String name) {
        try {
            int affected = virtualNodeMapper.markRestored(id, parentId, path, now);
            if (affected != SINGLE_AFFECTED_ROW) {
                throw new BusinessException(ErrorCode.CONFLICT, MSG_CONCURRENT_MODIFIED);
            }
        } catch (DataIntegrityViolationException ex) {
            if (SqlStateUtils.isUniqueViolation(ex)) {
                throw new BusinessException(ErrorCode.CONFLICT, "目标目录下已存在同名节点: " + name);
            }
            throw ex;
        }
    }

    /**
     * 公共回滚一致性校验框架（须在锁定 {@code virtual_node} 后调用以防并发竞态）
     *
     * @param snapshots  已锁定的批次快照记录
     * @param lockedById 已锁定的虚拟节点映射
     */
    private void validateCommonConsistency(
        List<OperationSnapshot> snapshots,
        Map<Long, VirtualNode> lockedById
    ) {
        Map<Long, Long> maxIdByNode = HashMap.newHashMap(snapshots.size());
        for (OperationSnapshot row : snapshots) {
            VirtualNode current = lockedById.get(row.getTargetNodeId());
            if (current == null || current.getStatus() == VirtualNodeStatus.PURGED) {
                throw new BusinessException(ErrorCode.CONFLICT, MSG_NODE_PURGED);
            }
            maxIdByNode.merge(row.getTargetNodeId(), row.getId(), Math::max);
        }

        List<NodeLatestSnapshotProjection> projections =
            operationSnapshotMapper.selectLatestCommittedSnapshotIds(maxIdByNode.keySet());
        if (projections != null) {
            for (NodeLatestSnapshotProjection p : projections) {
                Long batchMaxId = maxIdByNode.get(p.getTargetNodeId());
                if (p.getLatestSnapshotId() != null && batchMaxId != null && p.getLatestSnapshotId() > batchMaxId) {
                    throw new BusinessException(ErrorCode.CONFLICT, MSG_NEWER_SNAPSHOT);
                }
            }
        }

        for (OperationSnapshot row : snapshots) {
            VirtualNode current = lockedById.get(row.getTargetNodeId());
            NodeStateSnapshot after = row.getAfterState();
            if (current.getStatus() != after.status()
                || !Objects.equals(current.getParentId(), after.parentId())
                || !Objects.equals(current.getName(), after.name())) {
                throw new BusinessException(ErrorCode.CONFLICT, MSG_STATE_MISMATCH);
            }
        }
    }

    private SnapshotRollbackResponse applyPlansAndFinish(
        String batchId,
        OperationType opType,
        int expectedSnapshotCount,
        List<RollbackPlan> plans,
        Map<Long, VirtualNode> lockedById,
        int fallbackToRootCount
    ) {
        List<DescendantUpdate> descendants = computeDescendantUpdates(plans, lockedById);
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        for (RollbackPlan plan : plans) {
            applyLocationUpdate(plan.node().getId(), plan.destParentId(), plan.newName(), plan.newLogicalPath(), now);
        }
        for (DescendantUpdate update : descendants) {
            int affected = virtualNodeMapper.updateLogicalPath(update.nodeId(), update.newLogicalPath(), now);
            if (affected != SINGLE_AFFECTED_ROW) {
                throw new BusinessException(ErrorCode.CONFLICT, MSG_CONCURRENT_MODIFIED);
            }
        }
        int marked = operationSnapshotMapper.markBatchRolledBack(batchId, now);
        if (marked != expectedSnapshotCount) {
            throw new BusinessException(ErrorCode.CONFLICT, MSG_CONCURRENT_MODIFIED);
        }
        log.info("回滚操作快照批次成功: batchId={}, opType={}, restored={}, cascaded={}, fallbackToRoot={}",
            batchId, opType, plans.size(), descendants.size(), fallbackToRootCount);
        return new SnapshotRollbackResponse(batchId, opType, plans.size(), descendants.size(), fallbackToRootCount, now);
    }

    private void applyLocationUpdate(Long id, Long parentId, String name, String path, Instant now) {
        try {
            int affected = virtualNodeMapper.updateLocationAndPath(id, parentId, name, path, now);
            if (affected != SINGLE_AFFECTED_ROW) {
                throw new BusinessException(ErrorCode.CONFLICT, MSG_CONCURRENT_MODIFIED);
            }
        } catch (DataIntegrityViolationException ex) {
            if (SqlStateUtils.isUniqueViolation(ex)) {
                throw new BusinessException(ErrorCode.CONFLICT, "目标目录下已存在同名节点: " + name);
            }
            throw ex;
        }
    }

    private void checkBatchAndDbNameConflict(
        VirtualNode current,
        long destParentId,
        String targetName,
        Set<String> batchKeys
    ) {
        if (!batchKeys.add(destParentId + BATCH_KEY_SEPARATOR + targetName)) {
            throw new BusinessException(ErrorCode.CONFLICT, "回滚批次内存在同名冲突: " + targetName);
        }
        VirtualNode conflict = virtualNodeMapper.selectActiveByParentIdAndName(destParentId, targetName);
        if (conflict != null && !Objects.equals(conflict.getId(), current.getId())) {
            throw new BusinessException(ErrorCode.CONFLICT, "目标目录下已存在同名节点: " + targetName);
        }
    }

    private List<DescendantUpdate> computeDescendantUpdates(
        List<RollbackPlan> plans,
        Map<Long, VirtualNode> lockedById
    ) {
        return computeDescendantUpdatesByStatus(plans, lockedById, VirtualNodeStatus.ACTIVE);
    }

    private List<DescendantUpdate> computeDescendantUpdatesByStatus(
        List<RollbackPlan> plans,
        Map<Long, VirtualNode> lockedById,
        VirtualNodeStatus expectedStatus
    ) {
        Map<Long, List<VirtualNode>> childrenByParent = HashMap.newHashMap(lockedById.size());
        for (VirtualNode n : lockedById.values()) {
            if (n != null && n.getStatus() == expectedStatus && n.getParentId() != null) {
                childrenByParent.computeIfAbsent(n.getParentId(), k -> new ArrayList<>()).add(n);
            }
        }
        Comparator<VirtualNode> byId = Comparator.comparing(VirtualNode::getId);
        for (List<VirtualNode> children : childrenByParent.values()) {
            children.sort(byId);
        }
        List<DescendantUpdate> updates = new ArrayList<>();
        Set<Long> visited = HashSet.newHashSet(lockedById.size());
        Deque<PathCursor> queue = new ArrayDeque<>();
        for (RollbackPlan plan : plans) {
            if (plan.node().getNodeType() == VirtualNodeType.DIR && visited.add(plan.node().getId())) {
                queue.add(new PathCursor(plan.node().getId(), plan.newLogicalPath(), 0));
            }
        }
        while (!queue.isEmpty()) {
            PathCursor cursor = queue.poll();
            List<VirtualNode> children = childrenByParent.get(cursor.nodeId());
            if (children == null || children.isEmpty()) {
                continue;
            }
            for (VirtualNode child : children) {
                if (!visited.add(child.getId())) {
                    throw new BusinessException(ErrorCode.CONFLICT, "目录结构异常，检测到循环引用");
                }
                if (cursor.depth() >= MAX_ANCESTOR_DEPTH) {
                    throw new BusinessException(ErrorCode.BAD_REQUEST, "目录层级超出最大允许深度");
                }
                String childPath = VfsPathSupport.joinLogicalPath(cursor.logicalPath(), child.getName());
                updates.add(new DescendantUpdate(child.getId(), child.getParentId(), child.getName(), childPath));
                if (child.getNodeType() == VirtualNodeType.DIR) {
                    queue.add(new PathCursor(child.getId(), childPath, cursor.depth() + 1));
                }
            }
        }
        return updates;
    }

    private void verifyLockedActiveDescendantsComplete(Collection<Long> dirIds, Map<Long, VirtualNode> lockedById) {
        List<Long> descendantIds = virtualNodeMapper.selectActiveDescendantIds(dirIds);
        if (descendantIds == null || descendantIds.isEmpty()) {
            return;
        }
        for (Long id : descendantIds) {
            VirtualNode locked = lockedById.get(id);
            if (locked == null || locked.getStatus() != VirtualNodeStatus.ACTIVE) {
                throw new BusinessException(ErrorCode.CONFLICT, MSG_CONCURRENT_MODIFIED);
            }
        }
    }

    private void verifyLockedRecycledDescendantsComplete(Collection<Long> dirIds, Map<Long, VirtualNode> lockedById) {
        List<Long> descendantIds = virtualNodeMapper.selectRecycledDescendantIds(dirIds);
        if (descendantIds == null || descendantIds.isEmpty()) {
            return;
        }
        for (Long id : descendantIds) {
            VirtualNode locked = lockedById.get(id);
            if (locked == null || locked.getStatus() != VirtualNodeStatus.RECYCLED) {
                throw new BusinessException(ErrorCode.CONFLICT, MSG_CONCURRENT_MODIFIED);
            }
        }
    }

    private void validateActiveAncestorChain(VirtualNode startNode, Map<Long, VirtualNode> lockedById) {
        if (resolveReachableActiveDirectory(startNode.getParentId(), lockedById) == null
            && !Objects.equals(startNode.getParentId(), VfsPathSupport.ROOT_PARENT_ID)) {
            throw new BusinessException(ErrorCode.CONFLICT, MSG_CONCURRENT_MODIFIED);
        }
    }

    private String resolveLiveParentPath(Long parentId, Map<Long, VirtualNode> lockedById) {
        if (Objects.equals(parentId, VfsPathSupport.ROOT_PARENT_ID)) {
            return VfsPathSupport.ROOT_PATH;
        }
        VirtualNode parent = lockedById.get(parentId);
        if (parent == null || parent.getStatus() != VirtualNodeStatus.ACTIVE) {
            throw new BusinessException(ErrorCode.CONFLICT, MSG_CONCURRENT_MODIFIED);
        }
        return parent.getLogicalPath();
    }

    private ResolvedDir resolveReachableActiveDirectory(Long dirId, Map<Long, VirtualNode> lockedById) {
        if (dirId == null || dirId <= VfsPathSupport.ROOT_PARENT_ID) {
            return null;
        }
        Set<Long> chainIds = HashSet.newHashSet(lockedById.size());
        Long cursorId = dirId;
        int steps = 0;
        while (true) {
            if (cursorId == null || cursorId < VfsPathSupport.ROOT_PARENT_ID) {
                return null;
            }
            if (cursorId == VfsPathSupport.ROOT_PARENT_ID) {
                return new ResolvedDir(dirId, lockedById.get(dirId).getLogicalPath(), chainIds);
            }
            if (steps >= MAX_ANCESTOR_DEPTH || !chainIds.add(cursorId)) {
                return null;
            }
            VirtualNode node = lockedById.get(cursorId);
            if (node == null) {
                VirtualNode live = virtualNodeMapper.selectById(cursorId);
                if (live != null && live.getStatus() == VirtualNodeStatus.ACTIVE
                    && live.getNodeType() == VirtualNodeType.DIR) {
                    throw new BusinessException(ErrorCode.CONFLICT, MSG_CONCURRENT_MODIFIED);
                }
                return null;
            }
            if (node.getStatus() != VirtualNodeStatus.ACTIVE
                || node.getNodeType() != VirtualNodeType.DIR) {
                return null;
            }
            cursorId = node.getParentId();
            steps++;
        }
    }

    private Set<Long> collectTargetNodeIds(List<OperationSnapshot> snapshots) {
        Set<Long> ids = LinkedHashSet.newLinkedHashSet(snapshots.size());
        for (OperationSnapshot row : snapshots) {
            ids.add(row.getTargetNodeId());
        }
        return ids;
    }

    private List<Long> collectTargetDirIds(List<OperationSnapshot> snapshots) {
        List<Long> dirIds = new ArrayList<>();
        for (OperationSnapshot row : snapshots) {
            if (row.getAfterState().nodeType() == VirtualNodeType.DIR) {
                dirIds.add(row.getTargetNodeId());
            }
        }
        return dirIds;
    }

    private Map<Long, VirtualNode> lockNodesAsMap(Collection<Long> seedIds, Collection<Long> subtreeRootIds) {
        return indexById(virtualNodeMapper.selectSubtreeAndAncestorsForUpdate(seedIds, subtreeRootIds));
    }

    private Map<Long, VirtualNode> indexById(List<VirtualNode> locked) {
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

    /**
     * 已校验的可达活跃目标目录
     *
     * @param dirId       目标目录主键 ID
     * @param logicalPath 目标目录实时完整逻辑路径
     * @param chainIds    含自身及全部活跃祖先的节点 ID 集合
     */
    private record ResolvedDir(long dirId, String logicalPath, Set<Long> chainIds) {
    }

    /**
     * 顶层节点回滚落地计划
     *
     * @param node           当前虚拟节点实体
     * @param destParentId   回滚目标父目录 ID
     * @param newName        回滚目标名称
     * @param newLogicalPath 计算后的新完整逻辑路径
     */
    private record RollbackPlan(VirtualNode node, long destParentId, String newName, String newLogicalPath) {
    }

    /**
     * 后代路径级联更新记录
     *
     * @param nodeId         后代节点主键 ID
     * @param parentId       后代内部父节点 ID
     * @param name           后代节点名称
     * @param newLogicalPath 新完整逻辑路径
     */
    private record DescendantUpdate(Long nodeId, Long parentId, String name, String newLogicalPath) {
    }

    /**
     * 子树 BFS 路径传播游标
     *
     * @param nodeId      当前目录节点 ID
     * @param logicalPath 当前目录新完整路径
     * @param depth       相对根回滚目录的深度
     */
    private record PathCursor(Long nodeId, String logicalPath, int depth) {
    }

    /**
     * {@code RESTORE} 逆向回滚为回收态时的子树游标
     *
     * @param nodeId      当前目录节点 ID
     * @param logicalPath 当前目录恢复后的逻辑路径
     * @param deletedAt   原顶层删除时间
     * @param depth       相对根回滚目录的深度
     */
    private record RestoreRecycleCursor(Long nodeId, String logicalPath, Instant deletedAt, int depth) {
    }
}
