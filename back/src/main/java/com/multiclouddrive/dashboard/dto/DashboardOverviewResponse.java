package com.multiclouddrive.dashboard.dto;

import com.multiclouddrive.dedup.model.DedupTaskStatus;
import com.multiclouddrive.storage.model.HealthStatus;
import com.multiclouddrive.storage.model.StorageType;
import java.time.Instant;
import java.util.List;

/**
 * 多云全景监控总览脱敏响应
 *
 * @param generatedAt     响应生成时间（UTC）
 * @param capacitySummary 全局容量水位汇总
 * @param healthCounts    存储源五态健康计数
 * @param storageStats    活跃 VFS、物理对象与回收站统计
 * @param dedupSummary    去重收益与清洗累计汇总
 * @param sources         按权重降序、ID 升序排列的脱敏单源容量水位列表
 */
public record DashboardOverviewResponse(
    Instant generatedAt,
    CapacitySummary capacitySummary,
    HealthCounts healthCounts,
    StorageStats storageStats,
    DedupSummary dedupSummary,
    List<SourceCapacity> sources
) {
    /**
     * 全局容量水位汇总（全局使用率仅按已设配额且 {@code totalBytes > 0} 的存储源核算）
     *
     * @param knownCapacityTotalBytes    已设配额存储源总容量之和（字节）
     * @param knownCapacityUsedBytes     已设配额存储源已用容量之和（字节）
     * @param totalUsedBytes             全部存储源已用容量之和（字节）
     * @param totalManagedFileBytes      全部存储源纳管物理文件总字节数
     * @param usagePercent               全局容量使用率（百分比，保留 1 位小数并钳制于 [0, 100]；无可核算配额时为 {@code null}）
     * @param unknownCapacitySourceCount 未设有效配额（{@code totalBytes <= 0}）的存储源数量
     */
    public record CapacitySummary(
        long knownCapacityTotalBytes,
        long knownCapacityUsedBytes,
        long totalUsedBytes,
        long totalManagedFileBytes,
        Double usagePercent,
        long unknownCapacitySourceCount
    ) {
    }

    /**
     * 存储源五态健康计数
     *
     * @param online     在线源数量
     * @param degraded   降级源数量
     * @param offline    离线源数量
     * @param unverified 待探活源数量
     * @param disabled   已停用源数量
     * @param total      存储源总数
     */
    public record HealthCounts(
        long online,
        long degraded,
        long offline,
        long unverified,
        long disabled,
        long total
    ) {
    }

    /**
     * 全局存储结构统计
     *
     * @param activeFileCount      活跃可达文件节点数
     * @param activeDirectoryCount 活跃可达目录节点数
     * @param physicalObjectCount  纳管物理对象总数
     * @param recycledTopLevelCount 回收站顶层条目数
     * @param recycledFileCount    回收站内文件节点总数
     * @param recycledBytes        回收站内文件占用总字节数
     */
    public record StorageStats(
        long activeFileCount,
        long activeDirectoryCount,
        long physicalObjectCount,
        long recycledTopLevelCount,
        long recycledFileCount,
        long recycledBytes
    ) {
    }

    /**
     * 单存储源脱敏容量水位
     *
     * @param id               存储源主键 ID
     * @param name             存储源展示名称
     * @param sourceType       存储源类型
     * @param priorityWeight   写入路由优先级权重
     * @param healthStatus     健康状态
     * @param lastLatencyMs    最近一次探活耗时（毫秒）
     * @param lastProbedAt     最近一次探活时间
     * @param totalBytes       存储源总容量（字节）
     * @param usedBytes        存储源已用容量（字节）
     * @param managedFileCount 已纳管物理文件对象数量
     * @param managedFileBytes 已纳管物理文件对象总字节数
     * @param capacityKnown    是否已采集到有效总容量（{@code totalBytes > 0}）
     * @param usagePercent     单源使用率（百分比，保留 1 位小数并钳制于 [0, 100]；容量未知时为 {@code null}）
     * @param overQuota        是否超配额（{@code totalBytes > 0 && usedBytes > totalBytes}）
     */
    public record SourceCapacity(
        Long id,
        String name,
        StorageType sourceType,
        Integer priorityWeight,
        HealthStatus healthStatus,
        Integer lastLatencyMs,
        Instant lastProbedAt,
        long totalBytes,
        long usedBytes,
        long managedFileCount,
        long managedFileBytes,
        Boolean capacityKnown,
        Double usagePercent,
        Boolean overQuota
    ) {
    }

    /**
     * 最新已完成查重任务简要信息
     *
     * @param id               查重任务主键 ID
     * @param scopeSourceId    限定存储源 ID（全库跨源扫描时为 {@code null}）
     * @param scopeSourceName  限定存储源名称（全库扫描或源不存在时为 {@code null}）
     * @param status           任务状态
     * @param scannedFiles     扫描的活跃文件总数
     * @param duplicateGroups  命中冗余簇数
     * @param reclaimableBytes 扫描完成时核算的可释放空间（字节）
     * @param startedAt        任务开始时间
     * @param finishedAt       任务结束时间
     */
    public record LatestCompletedTask(
        Long id,
        Long scopeSourceId,
        String scopeSourceName,
        DedupTaskStatus status,
        long scannedFiles,
        long duplicateGroups,
        long reclaimableBytes,
        Instant startedAt,
        Instant finishedAt
    ) {
    }

    /**
     * 去重治理收益与清洗累计汇总（与查重中心同源对账）
     *
     * @param hasRunningTask             是否存在运行中的查重任务
     * @param latestCompletedTask        最新已完成查重任务简要（无历史任务时为 {@code null}）
     * @param initialReclaimableBytes    最新任务初始可释放空间（字节）
     * @param remainingReclaimableBytes  最新任务当前剩余可释放空间（字节）
     * @param resolvedReclaimableBytes   已治理可释放空间（初始减剩余，不低于 0）
     * @param pendingGroups              待处理冗余簇数
     * @param resolvedGroups             已解决冗余簇数
     * @param cleanBatchCount            累计已提交去重清洗批次数
     * @param cleanItemCount             累计已提交去重清洗项数（按文件级快照记录数计）
     */
    public record DedupSummary(
        Boolean hasRunningTask,
        LatestCompletedTask latestCompletedTask,
        long initialReclaimableBytes,
        long remainingReclaimableBytes,
        long resolvedReclaimableBytes,
        long pendingGroups,
        long resolvedGroups,
        long cleanBatchCount,
        long cleanItemCount
    ) {
    }
}
