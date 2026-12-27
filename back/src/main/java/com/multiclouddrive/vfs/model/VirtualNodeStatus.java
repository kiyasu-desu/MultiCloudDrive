package com.multiclouddrive.vfs.model;

/**
 * 逻辑虚拟目录树节点生命周期状态枚举，取值与数据库 {@code virtual_node.status} 约束一致
 */
public enum VirtualNodeStatus {

    /**
     * 正常可用状态
     */
    ACTIVE,

    /**
     * 虚拟回收站隔离状态
     */
    RECYCLED,

    /**
     * 已彻底物理销毁终态
     */
    PURGED
}
