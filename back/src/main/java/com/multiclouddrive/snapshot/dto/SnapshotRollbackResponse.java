package com.multiclouddrive.snapshot.dto;

import com.multiclouddrive.snapshot.model.OperationType;

import java.time.Instant;

/**
 * 操作快照批次一键回滚响应对象
 *
 * @param batchId                 已回滚的操作批次 UUID
 * @param opType                  原操作类型
 * @param restoredCount           直接回滚的顶层目标节点数
 * @param cascadedDescendantCount 级联重算逻辑路径的后代节点数
 * @param fallbackToRootCount     因原父目录失效回退根目录 {@code /} 的节点数
 * @param rolledBackAt            回滚完成时间
 */
public record SnapshotRollbackResponse(
    String batchId,
    OperationType opType,
    int restoredCount,
    int cascadedDescendantCount,
    int fallbackToRootCount,
    Instant rolledBackAt
) {
}
