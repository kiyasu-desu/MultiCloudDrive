package com.multiclouddrive.snapshot.dto;

import com.multiclouddrive.snapshot.model.OperationType;
import com.multiclouddrive.snapshot.model.SnapshotStatus;

import java.time.Instant;
import java.util.List;

/**
 * 操作快照批次分页列表响应
 *
 * @param page     当前页码（从 1 开始）
 * @param pageSize 每页条数
 * @param total    满足筛选条件的总批次数
 * @param items    当前页批次摘要列表
 */
public record SnapshotBatchPageResponse(
    int page,
    int pageSize,
    long total,
    List<SnapshotBatchSummary> items
) {

    /**
     * 构造空分页响应
     *
     * @param page     当前页码
     * @param pageSize 每页条数
     * @return 总数为 0 的空分页响应
     */
    public static SnapshotBatchPageResponse empty(int page, int pageSize) {
        return new SnapshotBatchPageResponse(page, pageSize, 0L, List.of());
    }

    /**
     * 单个操作快照批次摘要项
     *
     * @param batchId           操作批次 UUID
     * @param opType            操作类型
     * @param status            批次快照状态
     * @param targetCount       涉及的顶层目标节点数量
     * @param summary           可读变更摘要
     * @param rollbackable      当前是否允许一键回滚
     * @param nonRollbackReason 不可回滚原因（可回滚时为 {@code null}）
     * @param createdAt         操作提交时间
     * @param rolledBackAt      回滚完成时间（未回滚时为 {@code null}）
     */
    public record SnapshotBatchSummary(
        String batchId,
        OperationType opType,
        SnapshotStatus status,
        int targetCount,
        String summary,
        Boolean rollbackable,
        String nonRollbackReason,
        Instant createdAt,
        Instant rolledBackAt
    ) {
    }
}
