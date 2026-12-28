package com.multiclouddrive.vfs.dto;

import java.util.List;

/**
 * 虚拟目录直接子节点浏览响应对象
 *
 * @param parentId    当前浏览的父目录节点 ID（{@code 0} 表示逻辑根目录）
 * @param currentPath 当前目录完整逻辑路径
 * @param breadcrumbs 从根目录到当前目录的面包屑导航列表
 * @param items       直接子节点列表
 */
public record VfsChildrenResponse(
    Long parentId,
    String currentPath,
    List<BreadcrumbItem> breadcrumbs,
    List<VfsNodeResponse> items
) {

    /**
     * 面包屑导航项
     *
     * @param id          目录节点 ID（根目录为 {@code 0}）
     * @param name        目录展示名称
     * @param logicalPath 目录完整逻辑路径
     */
    public record BreadcrumbItem(
        Long id,
        String name,
        String logicalPath
    ) {
    }
}
