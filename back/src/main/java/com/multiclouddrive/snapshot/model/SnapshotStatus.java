package com.multiclouddrive.snapshot.model;

/**
 * 操作快照生命周期状态枚举，取值与数据库 {@code operation_snapshot.status} 约束一致
 */
public enum SnapshotStatus {

    /**
     * 已提交可撤回状态
     */
    COMMITTED,

    /**
     * 已完成回滚终态
     */
    ROLLED_BACK
}
