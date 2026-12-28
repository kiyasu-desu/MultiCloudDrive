package com.multiclouddrive.vfs.dto;

import java.util.List;

/**
 * 虚拟节点重命名与批量移动变更响应对象
 *
 * @param batchId                 本次操作写入 {@code operation_snapshot} 的批次 UUID
 * @param affectedCount           顶层受变更节点数量
 * @param cascadedDescendantCount 级联更新逻辑路径的活跃后代节点数量
 * @param affectedNodes           变更后的顶层节点脱敏视图列表
 */
public record VfsMutationResponse(
    String batchId,
    int affectedCount,
    int cascadedDescendantCount,
    List<VfsNodeResponse> affectedNodes
) {
}
