package com.multiclouddrive.dedup.dto;

/**
 * 批量安全清洗冗余副本响应结果
 *
 * @param taskId                    所属查重任务 ID
 * @param batchId                   本次写入 {@code DEDUP_CLEAN} 操作快照的批次 UUID
 * @param cleanedCount              实际移入回收站的冗余成员数量
 * @param affectedGroupCount        本次涉及的冗余簇数量
 * @param estimatedReclaimableBytes 按活跃物理对象差值核算的预计可释放空间（字节）
 */
public record DedupCleanResponse(
    Long taskId,
    String batchId,
    int cleanedCount,
    int affectedGroupCount,
    long estimatedReclaimableBytes
) {
}
