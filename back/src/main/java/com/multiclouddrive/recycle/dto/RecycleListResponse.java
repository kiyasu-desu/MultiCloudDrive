package com.multiclouddrive.recycle.dto;

import java.util.List;

/**
 * 虚拟回收站列表与全局汇总统计响应对象
 *
 * @param totalCount    回收站全部顶层条目数（不受筛选影响）
 * @param dirCount      回收站全部顶层目录数（不受筛选影响）
 * @param fileCount     回收站全部顶层文件数（不受筛选影响）
 * @param totalBytes    回收站全部顶层条目总字节数（不受筛选影响）
 * @param filteredCount 当前筛选条件下的返回条目数
 * @param items         筛选排序后的顶层回收条目列表
 */
public record RecycleListResponse(
    int totalCount,
    int dirCount,
    int fileCount,
    long totalBytes,
    int filteredCount,
    List<RecycleItemResponse> items
) {

    /**
     * 构建空回收站响应对象
     *
     * @return 全零统计与空列表响应
     */
    public static RecycleListResponse empty() {
        return new RecycleListResponse(0, 0, 0, 0L, 0, List.of());
    }
}
