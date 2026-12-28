package com.multiclouddrive.snapshot.service.impl;

import com.multiclouddrive.common.api.ErrorCode;
import com.multiclouddrive.common.exception.BusinessException;
import com.multiclouddrive.snapshot.entity.OperationSnapshot;
import com.multiclouddrive.snapshot.mapper.OperationSnapshotMapper;
import com.multiclouddrive.snapshot.model.NodeStateSnapshot;
import com.multiclouddrive.snapshot.model.OperationType;
import com.multiclouddrive.snapshot.model.SnapshotStatus;
import com.multiclouddrive.snapshot.service.OperationSnapshotRecorder;
import com.multiclouddrive.vfs.support.VfsPathSupport;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;

/**
 * 同事务操作快照记录服务实现
 */
@Slf4j
@Service
@RequiredArgsConstructor
@Transactional(rollbackFor = Exception.class)
public class OperationSnapshotRecorderImpl implements OperationSnapshotRecorder {

    /**
     * 操作快照表 Mapper
     */
    private final OperationSnapshotMapper operationSnapshotMapper;

    @Override
    public String recordBatch(OperationType opType, List<NodeChange> changes) {
        return persistBatch(opType, changes);
    }

    @Override
    public String recordSingle(
        OperationType opType,
        Long targetNodeId,
        NodeStateSnapshot beforeState,
        NodeStateSnapshot afterState
    ) {
        return persistBatch(opType, List.of(new NodeChange(targetNodeId, beforeState, afterState)));
    }

    private String persistBatch(OperationType opType, List<NodeChange> changes) {
        if (opType == null) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "操作快照类型不能为空");
        }
        if (changes == null || changes.isEmpty()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "操作快照变更列表不能为空");
        }
        for (NodeChange change : changes) {
            validateNodeChange(change);
        }

        String batchId = UUID.randomUUID().toString();
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        for (NodeChange change : changes) {
            OperationSnapshot snapshot = new OperationSnapshot();
            snapshot.setBatchId(batchId);
            snapshot.setOpType(opType);
            snapshot.setTargetNodeId(change.targetNodeId());
            snapshot.setBeforeState(change.beforeState());
            snapshot.setAfterState(change.afterState());
            snapshot.setStatus(SnapshotStatus.COMMITTED);
            snapshot.setCreatedAt(now);
            snapshot.setRolledBackAt(null);
            operationSnapshotMapper.insert(snapshot);
        }

        log.info("记录操作快照批次成功: batchId={}, opType={}, count={}", batchId, opType, changes.size());
        return batchId;
    }

    private void validateNodeChange(NodeChange change) {
        if (change == null) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "操作快照变更项不能为空");
        }
        VfsPathSupport.validateNodeId(change.targetNodeId());
        if (change.beforeState() == null || change.afterState() == null) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "操作快照变更前后状态不能为空");
        }
    }
}
