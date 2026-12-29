package com.multiclouddrive.recycle.dto;

/**
 * 虚拟节点批量软删除响应对象
 *
 * @param batchId                 本次操作写入 {@code operation_snapshot} 的批次 UUID
 * @param affectedCount           顶层受软删除节点数量
 * @param cascadedDescendantCount 随目录级联标记为 {@code RECYCLED} 的活跃后代节点数量
 */
public record RecycleSoftDeleteResponse(
    String batchId,
    int affectedCount,
    int cascadedDescendantCount
) {
}
