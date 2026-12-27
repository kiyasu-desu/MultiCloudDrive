package com.multiclouddrive.vfs.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.multiclouddrive.vfs.model.VirtualNodeStatus;
import com.multiclouddrive.vfs.model.VirtualNodeType;
import lombok.Data;

import java.time.Instant;

/**
 * 全局逻辑虚拟目录树节点实体，对应数据库表 {@code virtual_node}
 */
@Data
@TableName("virtual_node")
public class VirtualNode {

    /**
     * 虚拟节点主键 ID
     */
    @TableId(type = IdType.AUTO)
    private Long id;

    /**
     * 父节点 ID（{@code 0} 表示逻辑根目录）
     */
    private Long parentId;

    /**
     * 节点类型（{@code DIR} / {@code FILE}）
     */
    private VirtualNodeType nodeType;

    /**
     * 节点名称
     */
    private String name;

    /**
     * 完整逻辑虚拟路径
     */
    private String logicalPath;

    /**
     * 关联的物理文件对象 ID（目录节点或已彻底销毁节点为 {@code null}）
     */
    private Long fileObjectId;

    /**
     * 节点生命周期状态（{@code ACTIVE} / {@code RECYCLED} / {@code PURGED}）
     */
    private VirtualNodeStatus status;

    /**
     * 软删除前的父节点 ID
     */
    private Long originalParentId;

    /**
     * 移入虚拟回收站的时间
     */
    private Instant deletedAt;

    /**
     * 创建时间
     */
    private Instant createdAt;

    /**
     * 更新时间
     */
    private Instant updatedAt;
}
