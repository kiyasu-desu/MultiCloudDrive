package com.multiclouddrive.dedup.model;

/**
 * 冗余簇成员处置状态枚举，取值与数据库 {@code dedup_group_item.action_status} 约束一致
 */
public enum DedupItemActionStatus {

    /**
     * 待处置
     */
    PENDING,

    /**
     * 组内最后幸存副本标记保留
     */
    KEPT,

    /**
     * 已安全清洗移入虚拟回收站
     */
    CLEANED
}
