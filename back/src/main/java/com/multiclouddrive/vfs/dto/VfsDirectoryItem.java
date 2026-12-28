package com.multiclouddrive.vfs.dto;

import com.multiclouddrive.vfs.entity.VirtualNode;

import java.util.Objects;

/**
 * 轻量级虚拟目录树节点视图对象，供移动目标选择与存量扫描挂载目录选择复用
 *
 * @param id          目录节点主键 ID
 * @param parentId    父目录节点 ID（{@code 0} 表示逻辑根目录）
 * @param name        目录名称
 * @param logicalPath 完整逻辑路径
 */
public record VfsDirectoryItem(
    Long id,
    Long parentId,
    String name,
    String logicalPath
) {

    /**
     * 从虚拟目录实体构建轻量目录项
     *
     * @param node 虚拟目录节点实体
     * @return 轻量目录项
     */
    public static VfsDirectoryItem from(VirtualNode node) {
        Objects.requireNonNull(node, "node must not be null");
        return new VfsDirectoryItem(
            node.getId(),
            node.getParentId(),
            node.getName(),
            node.getLogicalPath()
        );
    }
}
