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
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.ArrayList;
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
     * 不可回滚原因：已还原目录存在新增或变更的活跃子节点
     */
    private static final String REASON_RESTORED_DIR_MODIFIED = "已还原目录内存在新增或变更的活跃子节点，请先处理后再回滚";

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

        List<SnapshotBatchSummary> items = new ArrayList<>(grouped.size());
        for (Map.Entry<String, List<OperationSnapshot>> entry : grouped.entrySet()) {
            List<OperationSnapshot> rows = entry.getValue();
            if (rows.isEmpty()) {
                continue;
            }
            OperationSnapshot first = rows.get(0);
            RollbackEval eval = evaluateRollbackability(rows, ctx);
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
        RollbackEval eval = evaluateRollbackability(rows, ctx);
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

    private RollbackEval evaluateRollbackability(List<OperationSnapshot> rows, EvalContext ctx) {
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
