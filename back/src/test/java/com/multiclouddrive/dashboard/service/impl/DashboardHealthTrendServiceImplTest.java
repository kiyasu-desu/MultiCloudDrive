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
import com.multiclouddrive.storage.model.HealthStatus;
import com.multiclouddrive.storage.model.StorageType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * {@link DashboardHealthTrendServiceImpl} 纯单元测试
 */
@ExtendWith(MockitoExtension.class)
class DashboardHealthTrendServiceImplTest {

    /** 模拟健康趋势聚合 Mapper */
    @Mock
    private DashboardHealthTrendMapper dashboardHealthTrendMapper;

    /** 模拟存储配置属性 */
    @Mock
    private StorageProperties storageProperties;

    /** 待测健康趋势服务 */
    @InjectMocks
    private DashboardHealthTrendServiceImpl service;

    /** 验证缺省 24h 窗口、无源空库返回空序列、降级阈值透传且不查询采样点 */
    @Test
    void shouldDefaultTo24hAndReturnEmptySeriesWhenNoSources() {
        when(storageProperties.getDegradedLatencyThresholdMs()).thenReturn(1500);
        when(dashboardHealthTrendMapper.selectSourceWindowSummaries(any(), any(), isNull())).thenReturn(List.of());
        ArgumentCaptor<Instant> fromCaptor = ArgumentCaptor.forClass(Instant.class);
        ArgumentCaptor<Instant> toCaptor = ArgumentCaptor.forClass(Instant.class);
        DashboardHealthTrendResponse resp = service.getHealthTrend(null, null, null);
        verify(dashboardHealthTrendMapper).selectSourceWindowSummaries(fromCaptor.capture(), toCaptor.capture(), isNull());
        assertThat(Duration.between(fromCaptor.getValue(), toCaptor.getValue())).isEqualTo(Duration.ofHours(24));
        assertThat(resp.window()).isEqualTo("24h");
        assertThat(resp.limitPerSource()).isEqualTo(60);
        assertThat(resp.degradedLatencyThresholdMs()).isEqualTo(1500);
        assertThat(resp.series()).isEmpty();
        assertThat(resp.from()).isEqualTo(fromCaptor.getValue());
        assertThat(resp.to()).isEqualTo(toCaptor.getValue());
        verify(dashboardHealthTrendMapper, never()).selectLimitedTrendPoints(any(), any(), any(), anyInt());
    }

    /** 验证全部时间窗口解析与各窗口起止跨度边界，以及非法窗口编码返回 400 */
    @Test
    void shouldParseAllWindowsAndRejectUnsupportedWindow() {
        List<String> codes = List.of("1h", "6h", "24h", "7d", "30d");
        List<Duration> durations = List.of(
            Duration.ofHours(1), Duration.ofHours(6), Duration.ofHours(24), Duration.ofDays(7), Duration.ofDays(30)
        );
        when(dashboardHealthTrendMapper.selectSourceWindowSummaries(any(), any(), isNull())).thenReturn(List.of());
        for (String code : codes) {
            DashboardHealthTrendResponse resp = service.getHealthTrend(code, null, null);
            assertThat(resp.window()).isEqualTo(code);
        }
        ArgumentCaptor<Instant> fromCaptor = ArgumentCaptor.forClass(Instant.class);
        ArgumentCaptor<Instant> toCaptor = ArgumentCaptor.forClass(Instant.class);
        verify(dashboardHealthTrendMapper, times(codes.size()))
            .selectSourceWindowSummaries(fromCaptor.capture(), toCaptor.capture(), isNull());
        for (int i = 0; i < codes.size(); i++) {
            assertThat(Duration.between(fromCaptor.getAllValues().get(i), toCaptor.getAllValues().get(i)))
                .isEqualTo(durations.get(i));
        }
        assertThat(HealthTrendWindow.fromCode(null)).isEqualTo(HealthTrendWindow.TWENTY_FOUR_HOURS);
        assertThat(HealthTrendWindow.fromCode(" 7D ").getCode()).isEqualTo("7d");
        assertThatThrownBy(() -> HealthTrendWindow.fromCode("2h"))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(ErrorCode.BAD_REQUEST);
    }

    /** 验证全窗口摘要聚合、可用率与平均延迟舍入、采样点正序排序、截断标记及自定义阈值透传 */
    @Test
    void shouldAggregateFullWindowSummaryAndSortLimitedPointsWithTruncatedFlag() {
        when(storageProperties.getDegradedLatencyThresholdMs()).thenReturn(2500);
        Instant t1 = Instant.parse("2026-12-29T10:00:00Z");
        Instant t2 = Instant.parse("2026-12-30T09:30:00Z");
        when(dashboardHealthTrendMapper.selectSourceWindowSummaries(any(), any(), isNull())).thenReturn(List.of(
            new TrendSourceSummaryRow(1L, "主仓", StorageType.S3, 80, HealthStatus.ONLINE,
                5L, 3L, 1L, 1L, 123.46D, 900),
            new TrendSourceSummaryRow(2L, "空源", StorageType.LOCAL, 60, HealthStatus.UNVERIFIED,
                0L, 0L, 0L, 0L, null, null)
        ));
        when(dashboardHealthTrendMapper.selectLimitedTrendPoints(any(), any(), isNull(), eq(2))).thenReturn(List.of(
            new TrendPointRow(1L, HealthStatus.ONLINE, 200, 1000L, t2),
            new TrendPointRow(1L, HealthStatus.DEGRADED, 1800, 900L, t1)
        ));
        DashboardHealthTrendResponse resp = service.getHealthTrend("24h", null, 2);
        assertThat(resp.window()).isEqualTo("24h");
        assertThat(resp.limitPerSource()).isEqualTo(2);
        assertThat(resp.degradedLatencyThresholdMs()).isEqualTo(2500);
        assertThat(resp.series()).hasSize(2);
        SourceHealthSeries first = resp.series().get(0);
        assertThat(first.storageSourceId()).isEqualTo(1L);
        assertThat(first.storageSourceName()).isEqualTo("主仓");
        assertThat(first.sourceType()).isEqualTo(StorageType.S3);
        assertThat(first.priorityWeight()).isEqualTo(80);
        assertThat(first.healthStatus()).isEqualTo(HealthStatus.ONLINE);
        assertThat(first.totalSampleCount()).isEqualTo(5L);
        assertThat(first.onlineCount()).isEqualTo(3L);
        assertThat(first.degradedCount()).isEqualTo(1L);
        assertThat(first.offlineCount()).isEqualTo(1L);
        assertThat(first.availabilityPercent()).isEqualTo(80.0D);
        assertThat(first.avgLatencyMs()).isEqualTo(123.5D);
        assertThat(first.maxLatencyMs()).isEqualTo(900);
        assertThat(first.truncated()).isTrue();
        assertThat(first.points()).containsExactly(
            new HealthTrendPoint(t1, HealthStatus.DEGRADED, 1800, 900L),
            new HealthTrendPoint(t2, HealthStatus.ONLINE, 200, 1000L)
        );
        SourceHealthSeries empty = resp.series().get(1);
        assertThat(empty.totalSampleCount()).isZero();
        assertThat(empty.availabilityPercent()).isNull();
        assertThat(empty.avgLatencyMs()).isNull();
        assertThat(empty.maxLatencyMs()).isNull();
        assertThat(empty.truncated()).isFalse();
        assertThat(empty.points()).isEmpty();
    }

    /** 验证单源筛选、缺省每源点数上限 60 与未截断场景 */
    @Test
    void shouldFilterSingleSourceWithoutTruncationUsingDefaultLimit() {
        when(storageProperties.getDegradedLatencyThresholdMs()).thenReturn(1500);
        Instant t1 = Instant.parse("2026-12-30T08:00:00Z");
        Instant t2 = Instant.parse("2026-12-30T08:10:00Z");
        Instant t3 = Instant.parse("2026-12-30T08:20:00Z");
        when(dashboardHealthTrendMapper.selectSourceWindowSummaries(any(), any(), eq(7L))).thenReturn(List.of(
            new TrendSourceSummaryRow(7L, "单源", StorageType.WEBDAV, 50, HealthStatus.DEGRADED,
                3L, 2L, 1L, 0L, 100.0D, 250)
        ));
        when(dashboardHealthTrendMapper.selectLimitedTrendPoints(any(), any(), eq(7L), eq(60))).thenReturn(List.of(
            new TrendPointRow(7L, HealthStatus.ONLINE, 80, 10L, t1),
            new TrendPointRow(7L, HealthStatus.ONLINE, 90, 11L, t2),
            new TrendPointRow(7L, HealthStatus.DEGRADED, 130, 12L, t3)
        ));
        DashboardHealthTrendResponse resp = service.getHealthTrend("1h", 7L, null);
        assertThat(resp.window()).isEqualTo("1h");
        assertThat(resp.limitPerSource()).isEqualTo(60);
        assertThat(resp.degradedLatencyThresholdMs()).isEqualTo(1500);
        assertThat(resp.series()).hasSize(1);
        SourceHealthSeries only = resp.series().get(0);
        assertThat(only.storageSourceId()).isEqualTo(7L);
        assertThat(only.availabilityPercent()).isEqualTo(100.0D);
        assertThat(only.avgLatencyMs()).isEqualTo(100.0D);
        assertThat(only.maxLatencyMs()).isEqualTo(250);
        assertThat(only.truncated()).isFalse();
        assertThat(only.points()).extracting(HealthTrendPoint::sampledAt).containsExactly(t1, t2, t3);
        verify(dashboardHealthTrendMapper).selectLimitedTrendPoints(any(), any(), eq(7L), eq(60));
    }

    /** 验证阈值配置为 null 时回退默认值，以及全源无采样时短路跳过采样点查询 */
    @Test
    void shouldFallbackDefaultThresholdAndShortCircuitWhenAllSourcesHaveNoSamples() {
        when(storageProperties.getDegradedLatencyThresholdMs()).thenReturn(null);
        when(dashboardHealthTrendMapper.selectSourceWindowSummaries(any(), any(), isNull())).thenReturn(List.of(
            new TrendSourceSummaryRow(1L, "源A", StorageType.LOCAL, 60, HealthStatus.UNVERIFIED,
                0L, 0L, 0L, 0L, null, null),
            new TrendSourceSummaryRow(2L, "源B", StorageType.S3, 40, HealthStatus.ONLINE,
                0L, 0L, 0L, 0L, null, null)
        ));
        DashboardHealthTrendResponse resp = service.getHealthTrend("6h", null, null);
        assertThat(resp.degradedLatencyThresholdMs())
            .isEqualTo(StorageProperties.DEFAULT_DEGRADED_LATENCY_THRESHOLD_MS);
        assertThat(resp.series()).hasSize(2);
        for (SourceHealthSeries series : resp.series()) {
            assertThat(series.totalSampleCount()).isZero();
            assertThat(series.availabilityPercent()).isNull();
            assertThat(series.avgLatencyMs()).isNull();
            assertThat(series.maxLatencyMs()).isNull();
            assertThat(series.truncated()).isFalse();
            assertThat(series.points()).isEmpty();
        }
        verify(dashboardHealthTrendMapper, never()).selectLimitedTrendPoints(any(), any(), any(), anyInt());
    }

    /** 验证非法窗口、非法存储源 ID、越界每源点数返回 400，不存在源返回 404 且不查询采样点 */
    @Test
    void shouldRejectInvalidParametersAndMissingSource() {
        assertError(() -> service.getHealthTrend("2h", null, null), ErrorCode.BAD_REQUEST);
        assertError(() -> service.getHealthTrend("24h", 0L, null), ErrorCode.BAD_REQUEST);
        assertError(() -> service.getHealthTrend("24h", -1L, null), ErrorCode.BAD_REQUEST);
        assertError(() -> service.getHealthTrend("24h", null, 0), ErrorCode.BAD_REQUEST);
        assertError(() -> service.getHealthTrend("24h", null, 201), ErrorCode.BAD_REQUEST);
        verifyNoInteractions(dashboardHealthTrendMapper);
        when(dashboardHealthTrendMapper.selectSourceWindowSummaries(any(), any(), eq(99L))).thenReturn(List.of());
        assertError(() -> service.getHealthTrend("24h", 99L, 10), ErrorCode.NOT_FOUND);
        verify(dashboardHealthTrendMapper, never()).selectLimitedTrendPoints(any(), any(), any(), anyInt());
    }

    private void assertError(org.assertj.core.api.ThrowableAssert.ThrowingCallable callable, ErrorCode errorCode) {
        assertThatThrownBy(callable)
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(errorCode);
    }
}
