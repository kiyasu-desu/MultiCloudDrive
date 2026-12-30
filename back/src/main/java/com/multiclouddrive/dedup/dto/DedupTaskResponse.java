package com.multiclouddrive.dedup.dto;

import com.multiclouddrive.dedup.entity.DedupTask;
import com.multiclouddrive.dedup.model.DedupTaskStatus;

import java.time.Duration;
import java.time.Instant;

/**
 * 查重任务状态与漏斗统计脱敏响应
 *
 * @param id               查重任务主键 ID
 * @param scopeSourceId    限定的存储源 ID（全库跨源扫描时为 {@code null}）
 * @param scopeSourceName  限定的存储源显示名称（全库扫描或源已删时为 {@code null}）
 * @param status           任务执行状态
 * @param scannedFiles     扫描的活跃非空文件总数
 * @param l1Candidates     L1 文件大小初筛候选数
 * @param l2Candidates     L2 快哈希筛选候选数
 * @param duplicateGroups  命中冗余簇数量
 * @param reclaimableBytes 按物理对象去重核算的可释放空间（字节）
 * @param errorMessage     脱敏失败原因或部分跳过告警摘要
 * @param startedAt        任务开始时间（UTC）
 * @param finishedAt       任务结束时间（运行中为 {@code null}）
 * @param durationMs       任务执行耗时毫秒数（运行中为 {@code null}）
 */
public record DedupTaskResponse(
    Long id,
    Long scopeSourceId,
    String scopeSourceName,
    DedupTaskStatus status,
    Integer scannedFiles,
    Integer l1Candidates,
    Integer l2Candidates,
    Integer duplicateGroups,
    Long reclaimableBytes,
    String errorMessage,
    Instant startedAt,
    Instant finishedAt,
    Long durationMs
) {

    /**
     * 零耗时常量（毫秒）
     */
    private static final long ZERO_DURATION_MS = 0L;

    /**
     * 零计数常量
     */
    private static final int ZERO_COUNT = 0;

    /**
     * 零字节常量
     */
    private static final long ZERO_BYTES = 0L;

    /**
     * 由持久化实体与可选存储源显示名构造脱敏响应对象
     *
     * @param task            查重任务实体
     * @param scopeSourceName 限定存储源显示名称（可为空）
     * @return 脱敏后的任务响应
     */
    public static DedupTaskResponse from(DedupTask task, String scopeSourceName) {
        Instant startedAt = task.getStartedAt();
        Instant finishedAt = task.getFinishedAt();
        Long durationMs = (startedAt != null && finishedAt != null)
            ? Math.max(ZERO_DURATION_MS, Duration.between(startedAt, finishedAt).toMillis())
            : null;
        return new DedupTaskResponse(
            task.getId(),
            task.getScopeSourceId(),
            scopeSourceName,
            task.getStatus(),
            task.getScannedFiles() != null ? task.getScannedFiles() : ZERO_COUNT,
            task.getL1Candidates() != null ? task.getL1Candidates() : ZERO_COUNT,
            task.getL2Candidates() != null ? task.getL2Candidates() : ZERO_COUNT,
            task.getDuplicateGroups() != null ? task.getDuplicateGroups() : ZERO_COUNT,
            task.getReclaimableBytes() != null ? task.getReclaimableBytes() : ZERO_BYTES,
            task.getErrorMessage(),
            startedAt,
            finishedAt,
            durationMs
        );
    }
}
