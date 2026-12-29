package com.multiclouddrive.snapshot.dto;

import com.multiclouddrive.snapshot.model.NodeStateSnapshot;
import com.multiclouddrive.snapshot.model.OperationType;
import com.multiclouddrive.snapshot.model.SnapshotStatus;
import com.multiclouddrive.vfs.entity.VirtualNode;
import com.multiclouddrive.vfs.model.VirtualNodeStatus;
import com.multiclouddrive.vfs.model.VirtualNodeType;

import java.time.Instant;
import java.util.List;

/**
 * 操作快照批次详情与逐节点状态对照响应
 *
 * @param batchId           操作批次 UUID
 * @param opType            操作类型
 * @param status            批次快照状态
 * @param targetCount       涉及的目标节点数量
 * @param summary           可读变更摘要
 * @param rollbackable      当前是否允许一键回滚
 * @param nonRollbackReason 不可回滚原因（可回滚时为 {@code null}）
 * @param createdAt         操作提交时间
 * @param rolledBackAt      回滚完成时间（未回滚时为 {@code null}）
 * @param items             逐节点变更前后及当前实时状态对照列表
 */
public record SnapshotBatchDetailResponse(
    String batchId,
    OperationType opType,
    SnapshotStatus status,
    int targetCount,
    String summary,
    Boolean rollbackable,
    String nonRollbackReason,
    Instant createdAt,
    Instant rolledBackAt,
    List<SnapshotItemDetail> items
) {

    /**
     * 单个虚拟节点的快照对照项
     *
     * @param snapshotId   快照记录主键 ID
     * @param targetNodeId 目标虚拟节点主键 ID
     * @param beforeState  变更前元数据快照
     * @param afterState   变更后元数据快照
     * @param currentState 当前实时数据库节点状态
     */
    public record SnapshotItemDetail(
        Long snapshotId,
        Long targetNodeId,
        NodeStateSnapshot beforeState,
        NodeStateSnapshot afterState,
        CurrentNodeState currentState
    ) {
    }

    /**
     * 目标虚拟节点当前实时状态摘要（不含物理存储凭证或对象键）
     *
     * @param exists           节点记录是否仍存在
     * @param nodeType         节点类型
     * @param parentId         当前父节点 ID
     * @param name             当前节点名称
     * @param logicalPath      当前完整逻辑路径
     * @param status           当前生命周期状态
     * @param originalParentId 软删除前原父节点 ID
     * @param deletedAt        移入回收站时间
     */
    public record CurrentNodeState(
        Boolean exists,
        VirtualNodeType nodeType,
        Long parentId,
        String name,
        String logicalPath,
        VirtualNodeStatus status,
        Long originalParentId,
        Instant deletedAt
    ) {

        /**
         * 从虚拟节点实体构建实时状态摘要
         *
         * @param node 虚拟节点实体（为空时返回不存在状态）
         * @return 实时状态摘要
         */
        public static CurrentNodeState from(VirtualNode node) {
            if (node == null) {
                return missing();
            }
            return new CurrentNodeState(
                Boolean.TRUE,
                node.getNodeType(),
                node.getParentId(),
                node.getName(),
                node.getLogicalPath(),
                node.getStatus(),
                node.getOriginalParentId(),
                node.getDeletedAt()
            );
        }

        /**
         * 构造节点已不存在时的状态摘要
         *
         * @return {@code exists = false} 的空状态摘要
         */
        public static CurrentNodeState missing() {
            return new CurrentNodeState(Boolean.FALSE, null, null, null, null, null, null, null);
        }
    }
}
