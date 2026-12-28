package com.multiclouddrive.snapshot.service;

import com.multiclouddrive.snapshot.model.NodeStateSnapshot;
import com.multiclouddrive.snapshot.model.OperationType;

import java.util.List;

/**
 * 同事务操作快照记录服务接口，供目录变更、回收站与查重清理等业务模块复用
 */
public interface OperationSnapshotRecorder {

    /**
     * 在当前事务内批量记录同一操作批次的节点变更前后状态快照
     *
     * @param opType  操作类型（不可为空）
     * @param changes 节点变更明细列表（不可为空）
     * @return 生成的操作批次 UUID（{@code batch_id}）
     */
    String recordBatch(OperationType opType, List<NodeChange> changes);

    /**
     * 在当前事务内记录单个节点的变更前后状态快照
     *
     * @param opType       操作类型（不可为空）
     * @param targetNodeId 目标虚拟节点主键 ID
     * @param beforeState  变更前节点状态快照（不可为空）
     * @param afterState   变更后节点状态快照（不可为空）
     * @return 生成的操作批次 UUID（{@code batch_id}）
     */
    String recordSingle(
        OperationType opType,
        Long targetNodeId,
        NodeStateSnapshot beforeState,
        NodeStateSnapshot afterState
    );

    /**
     * 单节点变更前后状态快照项
     *
     * @param targetNodeId 目标虚拟节点主键 ID
     * @param beforeState  变更前节点状态快照
     * @param afterState   变更后节点状态快照
     */
    record NodeChange(
        Long targetNodeId,
        NodeStateSnapshot beforeState,
        NodeStateSnapshot afterState
    ) {
    }
}
