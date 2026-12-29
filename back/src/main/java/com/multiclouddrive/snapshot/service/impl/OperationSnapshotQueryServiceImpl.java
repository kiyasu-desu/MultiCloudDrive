package com.multiclouddrive.snapshot.service.impl;

import com.multiclouddrive.common.api.ErrorCode;
import com.multiclouddrive.common.exception.BusinessException;
import com.multiclouddrive.snapshot.dto.SnapshotBatchDetailResponse;
import com.multiclouddrive.snapshot.dto.SnapshotBatchDetailResponse.CurrentNodeState;
import com.multiclouddrive.snapshot.dto.SnapshotBatchDetailResponse.SnapshotItemDetail;
import com.multiclouddrive.snapshot.dto.SnapshotBatchPageResponse;
import com.multiclouddrive.snapshot.dto.SnapshotBatchPageResponse.SnapshotBatchSummary;
import com.multiclouddrive.snapshot.entity.OperationSnapshot;
import com.multiclouddrive.snapshot.mapper.OperationSnapshotMapper;
import com.multiclouddrive.snapshot.model.NodeLatestSnapshotProjection;
import com.multiclouddrive.snapshot.model.NodeStateSnapshot;
import com.multiclouddrive.snapshot.model.OperationType;
import com.multiclouddrive.snapshot.model.SnapshotStatus;
import com.multiclouddrive.snapshot.service.OperationSnapshotQueryService;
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
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 操作快照批次查询、逐节点对照与可回滚预判服务实现
 */
@Slf4j
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class OperationSnapshotQueryServiceImpl implements OperationSnapshotQueryService {

    /**
     * 默认页码
     */
    private static final int DEFAULT_PAGE = 1;

    /**
     * 默认每页条数
     */
    private static final int DEFAULT_PAGE_SIZE = 20;

    /**
     * 最小页码
     */
    private static final int MIN_PAGE = 1;

    /**
     * 最小每页条数
     */
    private static final int MIN_PAGE_SIZE = 1;

    /**
     * 最大每页条数
     */
    private static final int MAX_PAGE_SIZE = 100;

    /**
     * 不可回滚原因：已回滚
     */
    private static final String REASON_ROLLED_BACK = "该操作批次已回滚";

    /**
     * 不可回滚原因：含已销毁节点
     */
    private static final String REASON_PURGED = "批次内包含已彻底销毁的节点，无法回滚";

    /**
     * 不可回滚原因：存在更新的已提交操作
     */
    private static final String REASON_NEWER_SNAPSHOT = "批次内节点存在更新的已提交操作，请先回滚较新批次";

    /**
     * 不可回滚原因：当前状态与快照变更后状态不一致
     */
    private static final String REASON_STATE_MISMATCH = "节点当前状态与快照变更后状态不一致，无法直接回滚";

    /**
     * 祖先链追溯最大深度上限（与数据库递归 CTE 及回滚实现对齐）
     */
    private static final int MAX_ANCESTOR_DEPTH = 1024;

    /**
     * 回滚批次内重名检测联合键分隔符
     */
    private static final String BATCH_KEY_SEPARATOR = "\0";

    /**
     * 不可回滚原因：已还原目录存在新增或变更的活跃子节点
     */
    private static final String REASON_RESTORED_DIR_MODIFIED = "已还原目录内存在新增或变更的活跃子节点，请先处理后再回滚";

    /**
     * 不可回滚原因：MOVE 回滚将导致目录成环
     */
    private static final String REASON_MOVE_CYCLE = "目标父目录位于待回滚目录自身或子孙子树内，回滚将形成循环引用";

    /**
     * 不可回滚原因：目标目录存在同名活跃节点
     */
    private static final String REASON_NAME_CONFLICT = "回滚目标目录下已存在同名活跃节点，请先处理冲突后再回滚";

    /**
     * 不可回滚原因：同批次内存在目标位置同名冲突
     */
    private static final String REASON_BATCH_NAME_CONFLICT = "回滚批次内存在目标位置同名冲突，无法直接回滚";

    /**
     * 未知名称/路径占位文案
     */
    private static final String UNKNOWN_LABEL = "未知节点";

    /**
     * 操作快照表 Mapper
     */
    private final OperationSnapshotMapper operationSnapshotMapper;

    /**
     * 虚拟节点表 Mapper
     */
    private final VirtualNodeMapper virtualNodeMapper;

    @Override
    public SnapshotBatchPageResponse listBatches(
        OperationType opType,
        SnapshotStatus status,
        String keyword,
        Integer page,
        Integer pageSize
    ) {
        int resolvedPage = page == null ? DEFAULT_PAGE : page;
        int resolvedPageSize = pageSize == null ? DEFAULT_PAGE_SIZE : pageSize;
        if (resolvedPage < MIN_PAGE) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "页码必须大于等于 1");
        }
        if (resolvedPageSize < MIN_PAGE_SIZE || resolvedPageSize > MAX_PAGE_SIZE) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "每页条数必须在 1 到 100 之间");
        }

        String opTypeName = opType == null ? null : opType.name();
        String statusName = status == null ? null : status.name();
        String keywordPattern = buildKeywordPattern(keyword);

        long total = operationSnapshotMapper.countBatches(opTypeName, statusName, keywordPattern);
        if (total == 0L) {
            return SnapshotBatchPageResponse.empty(resolvedPage, resolvedPageSize);
        }
        long offset = (long) (resolvedPage - 1) * resolvedPageSize;
        if (offset >= total) {
            return new SnapshotBatchPageResponse(resolvedPage, resolvedPageSize, total, List.of());
        }

        List<String> batchIds = operationSnapshotMapper.selectBatchIdsPage(
            opTypeName, statusName, keywordPattern, resolvedPageSize, offset
        );
        if (batchIds == null || batchIds.isEmpty()) {
            return new SnapshotBatchPageResponse(resolvedPage, resolvedPageSize, total, List.of());
        }

        List<OperationSnapshot> snapshots = operationSnapshotMapper.selectByBatchIds(batchIds);
        Map<String, List<OperationSnapshot>> grouped = groupByBatchOrder(batchIds, snapshots);
        EvalContext ctx = loadEvaluationContext(snapshots);
        Map<String, RollbackEval> evalByBatchId = evaluateBatchesRollbackability(grouped.values(), ctx);

        List<SnapshotBatchSummary> items = new ArrayList<>(grouped.size());
        for (Map.Entry<String, List<OperationSnapshot>> entry : grouped.entrySet()) {
            List<OperationSnapshot> rows = entry.getValue();
            if (rows.isEmpty()) {
                continue;
            }
            OperationSnapshot first = rows.get(0);
            RollbackEval eval = evalByBatchId.getOrDefault(entry.getKey(), RollbackEval.allowed());
            items.add(new SnapshotBatchSummary(
                entry.getKey(),
                first.getOpType(),
                resolveBatchStatus(rows),
                rows.size(),
                buildSummary(first.getOpType(), rows),
                eval.rollbackable(),
                eval.reason(),
                resolveMaxCreatedAt(rows),
                resolveMaxRolledBackAt(rows)
            ));
        }
        log.debug("分页查询操作快照批次: page={}, pageSize={}, total={}, returned={}",
            resolvedPage, resolvedPageSize, total, items.size());
        return new SnapshotBatchPageResponse(resolvedPage, resolvedPageSize, total, items);
    }

    @Override
    public SnapshotBatchDetailResponse getBatchDetail(String batchId) {
        if (batchId == null || batchId.isBlank()) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "操作快照批次不存在");
        }
        String trimmedBatchId = batchId.trim();
        List<OperationSnapshot> rows = operationSnapshotMapper.selectByBatchId(trimmedBatchId);
        if (rows == null || rows.isEmpty()) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "操作快照批次不存在");
        }

        EvalContext ctx = loadEvaluationContext(rows);
        OperationSnapshot first = rows.get(0);
        RollbackEval eval = evaluateBatchesRollbackability(List.of(rows), ctx)
            .getOrDefault(trimmedBatchId, RollbackEval.allowed());
        List<SnapshotItemDetail> items = new ArrayList<>(rows.size());
        for (OperationSnapshot row : rows) {
            items.add(new SnapshotItemDetail(
                row.getId(),
                row.getTargetNodeId(),
                row.getBeforeState(),
                row.getAfterState(),
                CurrentNodeState.from(ctx.nodesById().get(row.getTargetNodeId()))
            ));
        }
        return new SnapshotBatchDetailResponse(
            trimmedBatchId,
            first.getOpType(),
            resolveBatchStatus(rows),
            rows.size(),
            buildSummary(first.getOpType(), rows),
            eval.rollbackable(),
            eval.reason(),
            resolveMaxCreatedAt(rows),
            resolveMaxRolledBackAt(rows),
            items
        );
    }

    private EvalContext loadEvaluationContext(List<OperationSnapshot> snapshots) {
        if (snapshots == null || snapshots.isEmpty()) {
            return new EvalContext(Map.of(), Map.of(), Set.of());
        }
        Set<Long> nodeIds = LinkedHashSet.newLinkedHashSet(snapshots.size());
        List<Long> restoreDirSnapshotIds = new ArrayList<>();
        for (OperationSnapshot s : snapshots) {
            if (s.getTargetNodeId() != null) {
                nodeIds.add(s.getTargetNodeId());
            }
            if (s.getOpType() == OperationType.RESTORE
                && s.getStatus() == SnapshotStatus.COMMITTED
                && s.getAfterState() != null
                && s.getAfterState().nodeType() == VirtualNodeType.DIR
                && s.getId() != null) {
                restoreDirSnapshotIds.add(s.getId());
            }
        }

        Map<Long, VirtualNode> nodesById = HashMap.newHashMap(nodeIds.size());
        Map<Long, Long> latestCommittedByNode = HashMap.newHashMap(nodeIds.size());
        if (!nodeIds.isEmpty()) {
            List<VirtualNode> nodes = virtualNodeMapper.selectByIds(nodeIds);
            if (nodes != null) {
                for (VirtualNode node : nodes) {
                    if (node != null && node.getId() != null) {
                        nodesById.put(node.getId(), node);
                    }
                }
            }
            List<NodeLatestSnapshotProjection> projections =
                operationSnapshotMapper.selectLatestCommittedSnapshotIds(nodeIds);
            if (projections != null) {
                for (NodeLatestSnapshotProjection p : projections) {
                    if (p != null && p.getTargetNodeId() != null && p.getLatestSnapshotId() != null) {
                        latestCommittedByNode.put(p.getTargetNodeId(), p.getLatestSnapshotId());
                    }
                }
            }
        }

        Set<Long> blockedRestoreIds = Set.of();
        if (!restoreDirSnapshotIds.isEmpty()) {
            List<Long> ids = operationSnapshotMapper.selectRestoreSnapshotIdsWithNewerChildren(restoreDirSnapshotIds);
            if (ids != null && !ids.isEmpty()) {
                blockedRestoreIds = new HashSet<>(ids);
            }
        }
        return new EvalContext(nodesById, latestCommittedByNode, blockedRestoreIds);
    }

    private Map<String, RollbackEval> evaluateBatchesRollbackability(
        Collection<List<OperationSnapshot>> batches,
        EvalContext ctx
    ) {
        Map<String, RollbackEval> evalByBatch = LinkedHashMap.newLinkedHashMap(batches.size());
        List<List<OperationSnapshot>> candidates = new ArrayList<>();
        for (List<OperationSnapshot> rows : batches) {
            if (rows == null || rows.isEmpty()) {
                continue;
            }
            String batchId = rows.get(0).getBatchId();
            RollbackEval basic = evaluateBasicRollbackability(rows, ctx);
            evalByBatch.put(batchId, basic);
            if (Boolean.TRUE.equals(basic.rollbackable()) && rows.get(0).getOpType() != OperationType.RESTORE) {
                candidates.add(rows);
            }
        }
        if (candidates.isEmpty()) {
            return evalByBatch;
        }

        Map<Long, VirtualNode> knownNodes = new HashMap<>(ctx.nodesById());
        loadCandidateAncestorNodes(candidates, knownNodes);

        Map<String, List<TargetPlacement>> placementsByBatch = LinkedHashMap.newLinkedHashMap(candidates.size());
        Set<Long> targetParentIds = new HashSet<>();
        for (List<OperationSnapshot> rows : candidates) {
            String batchId = rows.get(0).getBatchId();
            OperationType opType = rows.get(0).getOpType();
            List<TargetPlacement> placements = new ArrayList<>(rows.size());
            Set<String> batchKeys = HashSet.newHashSet(rows.size());
            Set<Long> movingDirIds = opType == OperationType.MOVE ? collectMovingDirIds(rows) : Set.of();

            RollbackEval blockedEval = null;
            for (OperationSnapshot row : rows) {
                VirtualNode current = knownNodes.get(row.getTargetNodeId());
                long destParentId;
                String targetName;
                if (opType == OperationType.RENAME) {
                    destParentId = current.getParentId() != null ? current.getParentId() : VfsPathSupport.ROOT_PARENT_ID;
                    targetName = row.getBeforeState().name();
                } else {
                    Long origParentId = row.getBeforeState().parentId();
                    destParentId = VfsPathSupport.ROOT_PARENT_ID;
                    if (origParentId != null && origParentId > VfsPathSupport.ROOT_PARENT_ID) {
                        Set<Long> chainIds = resolveReachableActiveChain(origParentId, knownNodes);
                        if (chainIds != null) {
                            if (opType == OperationType.MOVE && hasMoveCycle(current, chainIds, movingDirIds)) {
                                blockedEval = RollbackEval.blocked(REASON_MOVE_CYCLE);
                                break;
                            }
                            destParentId = origParentId;
                        }
                    }
                    targetName = opType == OperationType.MOVE ? current.getName() : row.getBeforeState().name();
                }
                if (!batchKeys.add(destParentId + BATCH_KEY_SEPARATOR + targetName)) {
                    blockedEval = RollbackEval.blocked(REASON_BATCH_NAME_CONFLICT);
                    break;
                }
                placements.add(new TargetPlacement(current.getId(), destParentId, targetName));
            }

            if (blockedEval != null) {
                evalByBatch.put(batchId, blockedEval);
            } else {
                placementsByBatch.put(batchId, placements);
                for (TargetPlacement placement : placements) {
                    targetParentIds.add(placement.destParentId());
                }
            }
        }

        if (placementsByBatch.isEmpty() || targetParentIds.isEmpty()) {
            return evalByBatch;
        }
        Map<Long, Map<String, Long>> activeIdByParentAndName = loadActiveIdByParentAndName(targetParentIds);
        for (Map.Entry<String, List<TargetPlacement>> entry : placementsByBatch.entrySet()) {
            for (TargetPlacement placement : entry.getValue()) {
                Map<String, Long> names = activeIdByParentAndName.get(placement.destParentId());
                Long existingId = names == null ? null : names.get(placement.targetName());
                if (existingId != null && !Objects.equals(existingId, placement.targetNodeId())) {
                    evalByBatch.put(entry.getKey(), RollbackEval.blocked(REASON_NAME_CONFLICT));
                    break;
                }
            }
        }
        return evalByBatch;
    }

    private void loadCandidateAncestorNodes(
        List<List<OperationSnapshot>> candidates,
        Map<Long, VirtualNode> knownNodes
    ) {
        Set<Long> queriedIds = new HashSet<>(knownNodes.keySet());
        Set<Long> frontier = new LinkedHashSet<>();
        for (List<OperationSnapshot> rows : candidates) {
            OperationType opType = rows.get(0).getOpType();
            if (opType == OperationType.RENAME) {
                continue;
            }
            for (OperationSnapshot row : rows) {
                Long origParentId = row.getBeforeState() == null ? null : row.getBeforeState().parentId();
                if (origParentId != null && origParentId > VfsPathSupport.ROOT_PARENT_ID
                    && !knownNodes.containsKey(origParentId) && queriedIds.add(origParentId)) {
                    frontier.add(origParentId);
                }
            }
        }

        int depth = 0;
        while (!frontier.isEmpty() && depth < MAX_ANCESTOR_DEPTH) {
            List<VirtualNode> fetched = virtualNodeMapper.selectByIds(frontier);
            Set<Long> nextFrontier = new LinkedHashSet<>();
            if (fetched != null) {
                for (VirtualNode node : fetched) {
                    if (node == null || node.getId() == null) {
                        continue;
                    }
                    knownNodes.put(node.getId(), node);
                    Long parentId = node.getParentId();
                    if (node.getStatus() == VirtualNodeStatus.ACTIVE
                        && node.getNodeType() == VirtualNodeType.DIR
                        && parentId != null && parentId > VfsPathSupport.ROOT_PARENT_ID
                        && !knownNodes.containsKey(parentId) && queriedIds.add(parentId)) {
                        nextFrontier.add(parentId);
                    }
                }
            }
            frontier = nextFrontier;
            depth++;
        }
    }

    private Set<Long> resolveReachableActiveChain(long dirId, Map<Long, VirtualNode> knownNodes) {
        Set<Long> chainIds = HashSet.newHashSet(16);
        Long cursorId = dirId;
        int steps = 0;
        while (true) {
            if (cursorId == null || cursorId < VfsPathSupport.ROOT_PARENT_ID) {
                return null;
            }
            if (cursorId == VfsPathSupport.ROOT_PARENT_ID) {
                return chainIds;
            }
            if (steps >= MAX_ANCESTOR_DEPTH || !chainIds.add(cursorId)) {
                return null;
            }
            VirtualNode node = knownNodes.get(cursorId);
            if (node == null || node.getStatus() != VirtualNodeStatus.ACTIVE
                || node.getNodeType() != VirtualNodeType.DIR) {
                return null;
            }
            cursorId = node.getParentId();
            steps++;
        }
    }

    private Set<Long> collectMovingDirIds(List<OperationSnapshot> rows) {
        Set<Long> movingDirIds = new HashSet<>();
        for (OperationSnapshot row : rows) {
            if (row.getAfterState() != null && row.getAfterState().nodeType() == VirtualNodeType.DIR) {
                movingDirIds.add(row.getTargetNodeId());
            }
        }
        return movingDirIds;
    }

    private boolean hasMoveCycle(VirtualNode current, Set<Long> chainIds, Set<Long> movingDirIds) {
        if (current.getNodeType() == VirtualNodeType.DIR && chainIds.contains(current.getId())) {
            return true;
        }
        for (Long ancestorId : chainIds) {
            if (movingDirIds.contains(ancestorId)) {
                return true;
            }
        }
        return false;
    }

    private Map<Long, Map<String, Long>> loadActiveIdByParentAndName(Set<Long> targetParentIds) {
        List<VirtualNode> rows = virtualNodeMapper.selectActiveIdParentNameByParentIds(targetParentIds);
        if (rows == null || rows.isEmpty()) {
            return Map.of();
        }
        Map<Long, Map<String, Long>> map = HashMap.newHashMap(targetParentIds.size());
        for (VirtualNode node : rows) {
            if (node == null || node.getId() == null || node.getParentId() == null || node.getName() == null) {
                continue;
            }
            map.computeIfAbsent(node.getParentId(), k -> new HashMap<>()).put(node.getName(), node.getId());
        }
        return map;
    }

    private RollbackEval evaluateBasicRollbackability(List<OperationSnapshot> rows, EvalContext ctx) {
        for (OperationSnapshot row : rows) {
            if (row.getStatus() == SnapshotStatus.ROLLED_BACK) {
                return RollbackEval.blocked(REASON_ROLLED_BACK);
            }
        }
        for (OperationSnapshot row : rows) {
            VirtualNode current = ctx.nodesById().get(row.getTargetNodeId());
            if (current == null || current.getStatus() == VirtualNodeStatus.PURGED) {
                return RollbackEval.blocked(REASON_PURGED);
            }
        }
        for (OperationSnapshot row : rows) {
            Long latestId = ctx.latestCommittedByNode().get(row.getTargetNodeId());
            if (latestId != null && row.getId() != null && latestId > row.getId()) {
                return RollbackEval.blocked(REASON_NEWER_SNAPSHOT);
            }
        }
        for (OperationSnapshot row : rows) {
            VirtualNode current = ctx.nodesById().get(row.getTargetNodeId());
            if (!matchesAfterState(current, row.getAfterState())) {
                return RollbackEval.blocked(REASON_STATE_MISMATCH);
            }
        }
        for (OperationSnapshot row : rows) {
            if (row.getOpType() == OperationType.RESTORE
                && row.getAfterState() != null
                && row.getAfterState().nodeType() == VirtualNodeType.DIR
                && ctx.blockedRestoreIds().contains(row.getId())) {
                return RollbackEval.blocked(REASON_RESTORED_DIR_MODIFIED);
            }
        }
        return RollbackEval.allowed();
    }

    private boolean matchesAfterState(VirtualNode current, NodeStateSnapshot afterState) {
        if (current == null || afterState == null) {
            return false;
        }
        return current.getStatus() == afterState.status()
            && Objects.equals(current.getParentId(), afterState.parentId())
            && Objects.equals(current.getName(), afterState.name());
    }

    private String buildSummary(OperationType opType, List<OperationSnapshot> rows) {
        OperationSnapshot first = rows.get(0);
        NodeStateSnapshot before = first.getBeforeState();
        NodeStateSnapshot after = first.getAfterState();
        if (rows.size() == 1) {
            return switch (opType) {
                case RENAME -> labelName(before) + " → " + labelName(after);
                case MOVE -> labelPath(before) + " → " + labelPath(after);
                case SOFT_DELETE -> "移入回收站：" + labelPath(before);
                case DEDUP_CLEAN -> "查重清理：" + labelPath(before);
                case RESTORE -> "还原至 " + labelPath(after);
            };
        }
        String actionLabel = switch (opType) {
            case RENAME -> "重命名";
            case MOVE -> "移动";
            case SOFT_DELETE -> "移入回收站";
            case DEDUP_CLEAN -> "查重清理";
            case RESTORE -> "还原";
        };
        return labelName(before) + " 等 " + rows.size() + " 项" + actionLabel;
    }

    private Map<String, List<OperationSnapshot>> groupByBatchOrder(
        List<String> batchIds,
        List<OperationSnapshot> snapshots
    ) {
        Map<String, List<OperationSnapshot>> grouped = LinkedHashMap.newLinkedHashMap(batchIds.size());
        for (String id : batchIds) {
            grouped.put(id, new ArrayList<>());
        }
        if (snapshots != null) {
            for (OperationSnapshot s : snapshots) {
                List<OperationSnapshot> bucket = grouped.get(s.getBatchId());
                if (bucket != null) {
                    bucket.add(s);
                }
            }
        }
        return grouped;
    }

    private String buildKeywordPattern(String keyword) {
        if (keyword == null || keyword.isBlank()) {
            return null;
        }
        String escaped = keyword.trim()
            .replace("\\", "\\\\")
            .replace("%", "\\%")
            .replace("_", "\\_");
        return "%" + escaped + "%";
    }

    private SnapshotStatus resolveBatchStatus(List<OperationSnapshot> rows) {
        for (OperationSnapshot row : rows) {
            if (row.getStatus() == SnapshotStatus.ROLLED_BACK) {
                return SnapshotStatus.ROLLED_BACK;
            }
        }
        return SnapshotStatus.COMMITTED;
    }

    private Instant resolveMaxCreatedAt(List<OperationSnapshot> rows) {
        Instant max = null;
        for (OperationSnapshot row : rows) {
            if (row.getCreatedAt() != null && (max == null || row.getCreatedAt().isAfter(max))) {
                max = row.getCreatedAt();
            }
        }
        return max;
    }

    private Instant resolveMaxRolledBackAt(List<OperationSnapshot> rows) {
        Instant max = null;
        for (OperationSnapshot row : rows) {
            if (row.getRolledBackAt() != null && (max == null || row.getRolledBackAt().isAfter(max))) {
                max = row.getRolledBackAt();
            }
        }
        return max;
    }

    private String labelName(NodeStateSnapshot state) {
        return state != null && state.name() != null && !state.name().isBlank() ? state.name() : UNKNOWN_LABEL;
    }

    private String labelPath(NodeStateSnapshot state) {
        return state != null && state.logicalPath() != null && !state.logicalPath().isBlank()
            ? state.logicalPath()
            : UNKNOWN_LABEL;
    }

    /**
     * 批次可回滚预判共享上下文
     *
     * @param nodesById             当前数据库虚拟节点映射
     * @param latestCommittedByNode 各节点最新 {@code COMMITTED} 快照 ID 映射
     * @param blockedRestoreIds     存在较新活跃子节点的 {@code RESTORE} 快照 ID 集合
     */
    private record EvalContext(
        Map<Long, VirtualNode> nodesById,
        Map<Long, Long> latestCommittedByNode,
        Set<Long> blockedRestoreIds
    ) {
    }

    /**
     * 回滚预判目标落点描述
     *
     * @param targetNodeId 待回滚目标节点 ID
     * @param destParentId 回滚目标父目录 ID（失效时已按根目录 {@code 0} 计算）
     * @param targetName   回滚后目标名称
     */
    private record TargetPlacement(Long targetNodeId, long destParentId, String targetName) {
    }

    /**
     * 可回滚预判结果
     *
     * @param rollbackable 是否可回滚
     * @param reason       不可回滚原因
     */
    private record RollbackEval(Boolean rollbackable, String reason) {

        static RollbackEval allowed() {
            return new RollbackEval(Boolean.TRUE, null);
        }

        static RollbackEval blocked(String reason) {
            return new RollbackEval(Boolean.FALSE, reason);
        }
    }
}
