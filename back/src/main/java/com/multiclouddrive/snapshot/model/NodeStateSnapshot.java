package com.multiclouddrive.snapshot.model;

import com.multiclouddrive.vfs.entity.VirtualNode;
import com.multiclouddrive.vfs.model.VirtualNodeStatus;
import com.multiclouddrive.vfs.model.VirtualNodeType;

import java.time.Instant;
import java.util.Objects;

/**
 * 虚拟节点变更前后状态 JSONB 快照结构，供操作回滚与审计复用
 *
 * @param nodeType         节点类型（{@code DIR} / {@code FILE}）
 * @param parentId         父节点 ID（{@code 0} 表示逻辑根目录）
 * @param name             节点名称
 * @param logicalPath      完整逻辑虚拟路径
 * @param status           节点生命周期状态
 * @param originalParentId 软删除前的父节点 ID（未软删除时为 {@code null}）
 * @param deletedAt        移入回收站时间（未软删除时为 {@code null}）
 */
public record NodeStateSnapshot(
    VirtualNodeType nodeType,
    Long parentId,
    String name,
    String logicalPath,
    VirtualNodeStatus status,
    Long originalParentId,
    Instant deletedAt
) {

    /**
     * 从虚拟节点实体提取不可变状态快照
     *
     * @param node 虚拟节点实体
     * @return 节点状态快照
     */
    public static NodeStateSnapshot from(VirtualNode node) {
        Objects.requireNonNull(node, "node must not be null");
        return new NodeStateSnapshot(
            node.getNodeType(),
            node.getParentId(),
            node.getName(),
            node.getLogicalPath(),
            node.getStatus(),
            node.getOriginalParentId(),
            node.getDeletedAt()
        );
    }
}
