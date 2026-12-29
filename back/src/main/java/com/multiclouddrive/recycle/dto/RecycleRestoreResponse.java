package com.multiclouddrive.recycle.dto;

import com.multiclouddrive.vfs.model.VirtualNodeType;

import java.util.List;

/**
 * 虚拟回收站批量还原响应对象
 *
 * @param batchId                 本次还原写入 {@code operation_snapshot} 的批次 UUID
 * @param restoredCount           顶层已还原节点数量
 * @param cascadedDescendantCount 随目录级联还原并重算路径的后代节点数量
 * @param fallbackToRootCount     因原父目录失效而自动回退根目录 {@code /} 的顶层节点数量
 * @param items                   各顶层已还原节点的落地明细
 */
public record RecycleRestoreResponse(
    String batchId,
    int restoredCount,
    int cascadedDescendantCount,
    int fallbackToRootCount,
    List<RestoredItem> items
) {

    /**
     * 单个顶层还原节点落地结果明细
     *
     * @param nodeId         虚拟节点主键 ID
     * @param nodeType       节点类型（{@code DIR} / {@code FILE}）
     * @param name           节点名称
     * @param parentId       实际还原后的父目录 ID（{@code 0} 表示逻辑根目录）
     * @param logicalPath    实际还原后的完整逻辑路径
     * @param fallbackToRoot 是否因原父目录失效而自动回退至根目录
     */
    public record RestoredItem(
        Long nodeId,
        VirtualNodeType nodeType,
        String name,
        Long parentId,
        String logicalPath,
        Boolean fallbackToRoot
    ) {
    }
}
