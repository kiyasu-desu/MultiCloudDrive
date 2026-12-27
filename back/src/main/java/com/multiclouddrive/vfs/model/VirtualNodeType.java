package com.multiclouddrive.vfs.model;

/**
 * 逻辑虚拟目录树节点类型枚举，取值与数据库 {@code virtual_node.node_type} 约束一致
 */
public enum VirtualNodeType {

    /**
     * 逻辑目录节点
     */
    DIR,

    /**
     * 逻辑文件节点
     */
    FILE
}
