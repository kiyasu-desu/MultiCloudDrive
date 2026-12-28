package com.multiclouddrive.snapshot.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.multiclouddrive.snapshot.model.NodeStateSnapshot;
import com.multiclouddrive.snapshot.model.OperationType;
import com.multiclouddrive.snapshot.model.SnapshotStatus;
import com.multiclouddrive.snapshot.support.PostgresJsonbTypeHandler;
import lombok.Data;

import java.time.Instant;

/**
 * 操作快照事务实体，对应数据库表 {@code operation_snapshot}
 */
@Data
@TableName(value = "operation_snapshot", autoResultMap = true)
public class OperationSnapshot {

    /**
     * 快照记录主键 ID
     */
    @TableId(type = IdType.AUTO)
    private Long id;

    /**
     * 批量操作事务批次 UUID
     */
    private String batchId;

    /**
     * 操作类型（{@code MOVE} / {@code RENAME} / {@code SOFT_DELETE} / {@code RESTORE} / {@code DEDUP_CLEAN}）
     */
    private OperationType opType;

    /**
     * 受影响的虚拟节点主键 ID
     */
    private Long targetNodeId;

    /**
     * 变更前节点元数据 JSONB 快照
     */
    @TableField(typeHandler = PostgresJsonbTypeHandler.class)
    private NodeStateSnapshot beforeState;

    /**
     * 变更后节点元数据 JSONB 快照
     */
    @TableField(typeHandler = PostgresJsonbTypeHandler.class)
    private NodeStateSnapshot afterState;

    /**
     * 快照状态（{@code COMMITTED} / {@code ROLLED_BACK}）
     */
    private SnapshotStatus status;

    /**
     * 操作发生时间
     */
    private Instant createdAt;

    /**
     * 回滚执行时间
     */
    private Instant rolledBackAt;
}
