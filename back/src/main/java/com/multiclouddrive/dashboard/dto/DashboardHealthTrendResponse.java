package com.multiclouddrive.dashboard.dto;

import com.multiclouddrive.storage.model.HealthStatus;
import com.multiclouddrive.storage.model.StorageType;

import java.time.Instant;
import java.util.List;

/**
 * 多云全景监控看板存储源健康状态与响应延迟趋势脱敏响应
 *
 * @param window                     时间窗口编码（{@code 1h}/{@code 6h}/{@code 24h}/{@code 7d}/{@code 30d}）
 * @param from                       窗口起始时间（UTC，含）
 * @param to                         窗口结束时间（UTC，含）
 * @param limitPerSource             每个存储源允许返回的最大最新采样点数
 * @param degradedLatencyThresholdMs 降级延迟参考阈值（毫秒，来自服务端配置）
 * @param series                     按权重降序、ID 升序排列的存储源健康趋势序列
 */
public record DashboardHealthTrendResponse(
    String window,
    Instant from,
    Instant to,
    int limitPerSource,
    int degradedLatencyThresholdMs,
    List<SourceHealthSeries> series
) {

    /**
     * 单存储源全窗口健康摘要与限流采样点序列
     *
     * @param storageSourceId     存储源主键 ID
     * @param storageSourceName   存储源展示名称
     * @param sourceType          存储源类型
     * @param priorityWeight      写入路由优先级权重
     * @param healthStatus        存储源当前健康状态
     * @param totalSampleCount    全窗口采样总数
     * @param onlineCount         全窗口在线样本数
     * @param degradedCount       全窗口降级样本数
     * @param offlineCount        全窗口离线样本数
     * @param availabilityPercent 全窗口可用率（（在线 + 降级）/ 总数，百分比保留 1 位小数；无采样时为 {@code null}）
     * @param avgLatencyMs        全窗口平均响应延迟（毫秒，保留 1 位小数；无采样时为 {@code null}）
     * @param maxLatencyMs        全窗口最大响应延迟（毫秒；无采样时为 {@code null}）
     * @param truncated           采样点是否因超过 {@code limitPerSource} 而被截断
     * @param points              按 {@code sampledAt ASC} 排列的限流采样点列表（无采样时为空列表）
     */
    public record SourceHealthSeries(
        Long storageSourceId,
        String storageSourceName,
        StorageType sourceType,
        Integer priorityWeight,
        HealthStatus healthStatus,
        long totalSampleCount,
        long onlineCount,
        long degradedCount,
        long offlineCount,
        Double availabilityPercent,
        Double avgLatencyMs,
        Integer maxLatencyMs,
        Boolean truncated,
        List<HealthTrendPoint> points
    ) {
    }

    /**
     * 单个健康采样点
     *
     * @param sampledAt  采样时间
     * @param probeStatus 探活状态（{@code ONLINE} / {@code DEGRADED} / {@code OFFLINE}）
     * @param latencyMs  响应延迟（毫秒）
     * @param usedBytes  采样时已用空间（字节）
     */
    public record HealthTrendPoint(
        Instant sampledAt,
        HealthStatus probeStatus,
        int latencyMs,
        long usedBytes
    ) {
    }
}
