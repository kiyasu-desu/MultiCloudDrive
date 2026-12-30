package com.multiclouddrive.dedup.model;

/**
 * 查重扫描任务执行状态枚举，取值与数据库 {@code dedup_task.status} 约束一致
 */
public enum DedupTaskStatus {

    /**
     * 扫描任务执行中
     */
    RUNNING,

    /**
     * 扫描任务执行完成
     */
    COMPLETED,

    /**
     * 扫描任务执行失败或异常中断
     */
    FAILED
}
