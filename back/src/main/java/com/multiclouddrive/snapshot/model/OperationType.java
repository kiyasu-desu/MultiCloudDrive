package com.multiclouddrive.snapshot.model;

/**
 * 操作快照业务类型枚举，取值与数据库 {@code operation_snapshot.op_type} 约束一致
 */
public enum OperationType {

    /**
     * 逻辑移动
     */
    MOVE,

    /**
     * 逻辑重命名
     */
    RENAME,

    /**
     * 软删除入虚拟回收站
     */
    SOFT_DELETE,

    /**
     * 从虚拟回收站还原
     */
    RESTORE,

    /**
     * 查重冗余清理
     */
    DEDUP_CLEAN
}
