package com.multiclouddrive.dashboard.service.impl;

import com.multiclouddrive.common.api.ErrorCode;
import com.multiclouddrive.common.exception.BusinessException;
import com.multiclouddrive.config.StorageProperties;
import com.multiclouddrive.dashboard.dto.DashboardHealthTrendResponse;
import com.multiclouddrive.dashboard.dto.DashboardHealthTrendResponse.HealthTrendPoint;
import com.multiclouddrive.dashboard.dto.DashboardHealthTrendResponse.SourceHealthSeries;
import com.multiclouddrive.dashboard.mapper.DashboardHealthTrendMapper;
import com.multiclouddrive.dashboard.mapper.DashboardHealthTrendMapper.TrendPointRow;
import com.multiclouddrive.dashboard.mapper.DashboardHealthTrendMapper.TrendSourceSummaryRow;
import com.multiclouddrive.dashboard.model.HealthTrendWindow;
import com.multiclouddrive.dashboard.service.DashboardHealthTrendService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 多云全景监控看板存储源健康与延迟趋势聚合查询服务实现（只读 {@code REPEATABLE_READ} 快照）
 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class DashboardHealthTrendServiceImpl implements DashboardHealthTrendService {

    /** 合法存储源主键 ID 最小值 */
    private static final long MIN_VALID_ID = 1L;

    /** 零值常量 */
    private static final long ZERO = 0L;

    /** 默认每源采样点数上限 */
    private static final int DEFAULT_LIMIT_PER_SOURCE = 60;

    /** 最小每源采样点数上限 */
    private static final int MIN_LIMIT_PER_SOURCE = 1;

    /** 最大每源采样点数上限 */
    private static final int MAX_LIMIT_PER_SOURCE = 200;

    /** 百分比换算系数 */
    private static final double PERCENT_FACTOR = 100.0D;

    /** 百分比下限 */
    private static final double MIN_PERCENT = 0.0D;

    /** 百分比上限 */
    private static final double MAX_PERCENT = 100.0D;

    /** 保留 1 位小数时的舍入倍率 */
    private static final double ROUNDING_FACTOR = 10.0D;

    /** 健康趋势聚合 Mapper */
    private final DashboardHealthTrendMapper dashboardHealthTrendMapper;

    /** 存储属性配置（透传探活降级延迟阈值） */
    private final StorageProperties storageProperties;

    @Override
    public DashboardHealthTrendResponse getHealthTrend(String window, Long storageSourceId, Integer limitPerSource) {
        HealthTrendWindow trendWindow = HealthTrendWindow.fromCode(window);
        if (storageSourceId != null && storageSourceId < MIN_VALID_ID) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "存储源 ID 非法");
        }
        int resolvedLimit = resolveLimitPerSource(limitPerSource);
        Instant to = Instant.now().truncatedTo(ChronoUnit.MICROS);
        Instant from = to.minus(trendWindow.getDuration());
        List<TrendSourceSummaryRow> summaries =
            dashboardHealthTrendMapper.selectSourceWindowSummaries(from, to, storageSourceId);
        if (storageSourceId != null && (summaries == null || summaries.isEmpty())) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "存储源不存在");
        }
        int thresholdMs = resolveThresholdMs();
        if (summaries == null || summaries.isEmpty()) {
            return new DashboardHealthTrendResponse(
                trendWindow.getCode(), from, to, resolvedLimit, thresholdMs, List.of()
            );
        }
        int sourcesWithSamples = 0;
        for (TrendSourceSummaryRow summary : summaries) {
            if (summary != null && numberOrZero(summary.getTotalSampleCount()) > ZERO) {
                sourcesWithSamples++;
            }
        }
        Map<Long, List<HealthTrendPoint>> pointsBySourceId = sourcesWithSamples > 0
            ? loadPointsBySourceId(from, to, storageSourceId, resolvedLimit, sourcesWithSamples)
            : Map.of();
        List<SourceHealthSeries> series = new ArrayList<>(summaries.size());
        for (TrendSourceSummaryRow summary : summaries) {
            if (summary == null) {
                continue;
            }
            series.add(toSeries(summary, resolvedLimit, pointsBySourceId));
        }
        return new DashboardHealthTrendResponse(
            trendWindow.getCode(), from, to, resolvedLimit, thresholdMs, List.copyOf(series)
        );
    }

    private SourceHealthSeries toSeries(
        TrendSourceSummaryRow summary, int limitPerSource, Map<Long, List<HealthTrendPoint>> pointsBySourceId
    ) {
        long total = numberOrZero(summary.getTotalSampleCount());
        long online = numberOrZero(summary.getOnlineCount());
        long degraded = numberOrZero(summary.getDegradedCount());
        long offline = numberOrZero(summary.getOfflineCount());
        boolean hasSamples = total > ZERO;
        Double availabilityPercent = hasSamples ? computePercent(online + degraded, total) : null;
        Double avgLatencyMs = hasSamples && summary.getAvgLatencyMs() != null
            ? roundOneDecimal(summary.getAvgLatencyMs()) : null;
        Integer maxLatencyMs = hasSamples ? summary.getMaxLatencyMs() : null;
        List<HealthTrendPoint> points = pointsBySourceId.getOrDefault(summary.getStorageSourceId(), List.of());
        return new SourceHealthSeries(
            summary.getStorageSourceId(),
            summary.getStorageSourceName(),
            summary.getSourceType(),
            summary.getPriorityWeight(),
            summary.getHealthStatus(),
            total,
            online,
            degraded,
            offline,
            availabilityPercent,
            avgLatencyMs,
            maxLatencyMs,
            total > limitPerSource,
            points
        );
    }

    private Map<Long, List<HealthTrendPoint>> loadPointsBySourceId(
        Instant from, Instant to, Long storageSourceId, int limitPerSource, int expectedSourceCount
    ) {
        List<TrendPointRow> rows = dashboardHealthTrendMapper.selectLimitedTrendPoints(
            from, to, storageSourceId, limitPerSource
        );
        if (rows == null || rows.isEmpty()) {
            return Map.of();
        }
        Map<Long, List<HealthTrendPoint>> grouped = LinkedHashMap.newLinkedHashMap(expectedSourceCount);
        for (TrendPointRow row : rows) {
            if (row == null || row.getStorageSourceId() == null) {
                continue;
            }
            grouped.computeIfAbsent(row.getStorageSourceId(), key -> new ArrayList<>()).add(new HealthTrendPoint(
                row.getSampledAt(),
                row.getProbeStatus(),
                row.getLatencyMs() == null ? 0 : row.getLatencyMs(),
                numberOrZero(row.getUsedBytes())
            ));
        }
        Map<Long, List<HealthTrendPoint>> result = HashMap.newHashMap(grouped.size());
        Comparator<HealthTrendPoint> ascending = Comparator.comparing(
            HealthTrendPoint::sampledAt, Comparator.nullsLast(Comparator.naturalOrder())
        );
        for (Map.Entry<Long, List<HealthTrendPoint>> entry : grouped.entrySet()) {
            List<HealthTrendPoint> points = entry.getValue();
            points.sort(ascending);
            result.put(entry.getKey(), List.copyOf(points));
        }
        return result;
    }

    private int resolveLimitPerSource(Integer limitPerSource) {
        int resolved = limitPerSource == null ? DEFAULT_LIMIT_PER_SOURCE : limitPerSource;
        if (resolved < MIN_LIMIT_PER_SOURCE || resolved > MAX_LIMIT_PER_SOURCE) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "每源采样点数必须在 1 到 200 之间");
        }
        return resolved;
    }

    private int resolveThresholdMs() {
        Integer configured = storageProperties.getDegradedLatencyThresholdMs();
        return configured == null ? StorageProperties.DEFAULT_DEGRADED_LATENCY_THRESHOLD_MS : configured;
    }

    private double computePercent(long part, long total) {
        if (total <= ZERO) {
            return MIN_PERCENT;
        }
        double raw = ((double) part / (double) total) * PERCENT_FACTOR;
        double clamped = Math.min(MAX_PERCENT, Math.max(MIN_PERCENT, raw));
        return roundOneDecimal(clamped);
    }

    private double roundOneDecimal(double value) {
        return Math.round(value * ROUNDING_FACTOR) / ROUNDING_FACTOR;
    }

    private long numberOrZero(Long value) {
        return value == null ? ZERO : value;
    }
}
