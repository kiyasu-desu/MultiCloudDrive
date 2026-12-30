package com.multiclouddrive.dashboard.service.impl;

import com.multiclouddrive.dashboard.dto.DashboardOverviewResponse;
import com.multiclouddrive.dashboard.dto.DashboardOverviewResponse.CapacitySummary;
import com.multiclouddrive.dashboard.dto.DashboardOverviewResponse.DedupSummary;
import com.multiclouddrive.dashboard.dto.DashboardOverviewResponse.HealthCounts;
import com.multiclouddrive.dashboard.dto.DashboardOverviewResponse.LatestCompletedTask;
import com.multiclouddrive.dashboard.dto.DashboardOverviewResponse.StorageStats;
import com.multiclouddrive.dashboard.mapper.DashboardOverviewMapper;
import com.multiclouddrive.dashboard.mapper.DashboardOverviewMapper.DedupCleanStatsRow;
import com.multiclouddrive.dashboard.mapper.DashboardOverviewMapper.SourceCapacityRow;
import com.multiclouddrive.dashboard.mapper.DashboardOverviewMapper.StorageStatsRow;
import com.multiclouddrive.dedup.entity.DedupTask;
import com.multiclouddrive.dedup.mapper.DedupGroupMapper;
import com.multiclouddrive.dedup.mapper.DedupGroupMapper.TaskSummaryRow;
import com.multiclouddrive.dedup.mapper.DedupTaskMapper;
import com.multiclouddrive.dedup.model.DedupTaskStatus;
import com.multiclouddrive.storage.model.HealthStatus;
import com.multiclouddrive.storage.model.StorageType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import java.time.Instant;
import java.util.List;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link DashboardOverviewServiceImpl} 纯单元测试
 */
@ExtendWith(MockitoExtension.class)
class DashboardOverviewServiceImplTest {
    /** 模拟看板聚合 Mapper */
    @Mock
    private DashboardOverviewMapper dashboardOverviewMapper;
    /** 模拟查重任务 Mapper */
    @Mock
    private DedupTaskMapper dedupTaskMapper;
    /** 模拟冗余簇 Mapper */
    @Mock
    private DedupGroupMapper dedupGroupMapper;
    /** 待测总览服务 */
    @InjectMocks
    private DashboardOverviewServiceImpl service;

    /** 验证零源空库场景返回安全零值且不查询任务簇汇总 */
    @Test
    void shouldReturnZeroOverviewWhenNoSourcesAndNoHistory() {
        when(dashboardOverviewMapper.selectSourceCapacities()).thenReturn(List.of());
        when(dashboardOverviewMapper.selectStorageStats()).thenReturn(null);
        when(dashboardOverviewMapper.selectDedupCleanStats()).thenReturn(null);
        when(dedupTaskMapper.countRunningTasks()).thenReturn(0L);
        when(dedupTaskMapper.selectLatestByStatus(DedupTaskStatus.COMPLETED)).thenReturn(null);
        DashboardOverviewResponse resp = service.getOverview();
        assertThat(resp.generatedAt()).isNotNull();
        assertThat(resp.generatedAt().getNano() % 1_000).isZero();
        assertThat(resp.sources()).isEmpty();
        assertThat(resp.capacitySummary()).isEqualTo(new CapacitySummary(0, 0, 0, 0, null, 0));
        assertThat(resp.healthCounts()).isEqualTo(new HealthCounts(0, 0, 0, 0, 0, 0));
        assertThat(resp.storageStats()).isEqualTo(new StorageStats(0, 0, 0, 0, 0, 0));
        assertThat(resp.dedupSummary()).isEqualTo(new DedupSummary(false, null, 0, 0, 0, 0, 0, 0, 0));
        verify(dedupGroupMapper, never()).selectTaskGroupSummary(any());
    }

    /** 验证单源容量水位边界（未设配额、超配额）、五态健康计数、运行中任务与无历史完成任务 */
    @Test
    void shouldComputeCapacityBoundariesAndFiveStateHealthCounts() {
        when(dashboardOverviewMapper.selectSourceCapacities()).thenReturn(List.of(
            sourceRow(1L, "配额源", 1000L, 250L, 3L, 120L, 80, HealthStatus.ONLINE),
            sourceRow(2L, "未设配额源", 0L, 500L, 2L, 300L, 60, HealthStatus.DEGRADED),
            sourceRow(3L, "超配额源", 100L, 150L, 1L, 150L, 50, HealthStatus.OFFLINE),
            sourceRow(4L, "待探活源", 0L, 0L, null, null, 40, HealthStatus.UNVERIFIED),
            sourceRow(5L, "停用源", 0L, 0L, 0L, 0L, 20, HealthStatus.DISABLED)
        ));
        StorageStatsRow stats = new StorageStatsRow();
        stats.setActiveFileCount(11L);
        stats.setActiveDirectoryCount(2L);
        stats.setPhysicalObjectCount(13L);
        stats.setRecycledTopLevelCount(3L);
        stats.setRecycledFileCount(4L);
        stats.setRecycledBytes(5_000L);
        when(dashboardOverviewMapper.selectStorageStats()).thenReturn(stats);
        DedupCleanStatsRow clean = new DedupCleanStatsRow();
        clean.setCleanBatchCount(2L);
        clean.setCleanItemCount(6L);
        when(dashboardOverviewMapper.selectDedupCleanStats()).thenReturn(clean);
        when(dedupTaskMapper.countRunningTasks()).thenReturn(1L);
        when(dedupTaskMapper.selectLatestByStatus(DedupTaskStatus.COMPLETED)).thenReturn(null);
        DashboardOverviewResponse resp = service.getOverview();
        assertThat(resp.sources()).hasSize(5);
        DashboardOverviewResponse.SourceCapacity expectedKnown = new DashboardOverviewResponse.SourceCapacity(
            1L, "配额源", StorageType.LOCAL, 80, HealthStatus.ONLINE, 15,
            Instant.parse("2026-12-30T00:00:00Z"), 1000, 250, 3, 120, true, 25.0D, false
        );
        assertThat(resp.sources().get(0)).isEqualTo(expectedKnown);
        DashboardOverviewResponse.SourceCapacity unknown = resp.sources().get(1);
        assertThat(unknown.capacityKnown()).isFalse();
        assertThat(unknown.usagePercent()).isNull();
        assertThat(unknown.overQuota()).isFalse();
        assertThat(unknown.usedBytes()).isEqualTo(500L);
        DashboardOverviewResponse.SourceCapacity over = resp.sources().get(2);
        assertThat(over.capacityKnown()).isTrue();
        assertThat(over.usagePercent()).isEqualTo(100.0D);
        assertThat(over.overQuota()).isTrue();
        DashboardOverviewResponse.SourceCapacity emptyManaged = resp.sources().get(3);
        assertThat(emptyManaged.managedFileCount()).isZero();
        assertThat(emptyManaged.managedFileBytes()).isZero();
        assertThat(resp.capacitySummary()).isEqualTo(new CapacitySummary(1100, 400, 900, 570, 36.4D, 3));
        assertThat(resp.healthCounts()).isEqualTo(new HealthCounts(1, 1, 1, 1, 1, 5));
        assertThat(resp.storageStats()).isEqualTo(new StorageStats(11, 2, 13, 3, 4, 5_000));
        assertThat(resp.dedupSummary().hasRunningTask()).isTrue();
        assertThat(resp.dedupSummary().latestCompletedTask()).isNull();
        assertThat(resp.dedupSummary().cleanBatchCount()).isEqualTo(2L);
        assertThat(resp.dedupSummary().cleanItemCount()).isEqualTo(6L);
        verify(dedupGroupMapper, never()).selectTaskGroupSummary(any());
    }

    /** 验证全部源未设配额时全局使用率为空，以及已知容量源超配额时全局使用率钳制为 100 */
    @Test
    void shouldHandleGlobalUsagePercentWhenAllUnknownOrOverQuota() {
        when(dashboardOverviewMapper.selectSourceCapacities()).thenReturn(
            List.of(sourceRow(1L, "未知配额", 0L, 900L, 0L, 0L, 50, HealthStatus.UNVERIFIED)),
            List.of(sourceRow(2L, "超配额", 100L, 150L, 0L, 0L, 50, HealthStatus.ONLINE))
        );
        DashboardOverviewResponse allUnknown = service.getOverview();
        assertThat(allUnknown.capacitySummary().usagePercent()).isNull();
        assertThat(allUnknown.capacitySummary().unknownCapacitySourceCount()).isEqualTo(1L);
        assertThat(allUnknown.capacitySummary().knownCapacityTotalBytes()).isZero();
        DashboardOverviewResponse overQuota = service.getOverview();
        assertThat(overQuota.capacitySummary().usagePercent()).isEqualTo(100.0D);
        assertThat(overQuota.capacitySummary().knownCapacityTotalBytes()).isEqualTo(100L);
        assertThat(overQuota.capacitySummary().knownCapacityUsedBytes()).isEqualTo(150L);
        assertThat(overQuota.capacitySummary().unknownCapacitySourceCount()).isZero();
    }

    /** 验证最新已完成查重任务与冗余簇实时汇总同源对账，并计算已治理可释放空间 */
    @Test
    void shouldAggregateLatestCompletedTaskAndResolvedReclaimableBytes() {
        when(dashboardOverviewMapper.selectSourceCapacities()).thenReturn(List.of(
            sourceRow(9L, "主仓", 1000L, 100L, 1L, 100L, 50, HealthStatus.ONLINE)
        ));
        when(dashboardOverviewMapper.selectStorageStats()).thenReturn(new StorageStatsRow());
        DedupCleanStatsRow clean = new DedupCleanStatsRow();
        clean.setCleanBatchCount(3L);
        clean.setCleanItemCount(9L);
        when(dashboardOverviewMapper.selectDedupCleanStats()).thenReturn(clean);
        when(dedupTaskMapper.countRunningTasks()).thenReturn(0L);
        Instant startedAt = Instant.parse("2026-12-30T08:00:00Z");
        Instant finishedAt = Instant.parse("2026-12-30T08:01:00Z");
        DedupTask task = new DedupTask();
        task.setId(77L);
        task.setScopeSourceId(9L);
        task.setStatus(DedupTaskStatus.COMPLETED);
        task.setScannedFiles(12);
        task.setDuplicateGroups(4);
        task.setReclaimableBytes(7000L);
        task.setStartedAt(startedAt);
        task.setFinishedAt(finishedAt);
        when(dedupTaskMapper.selectLatestByStatus(DedupTaskStatus.COMPLETED)).thenReturn(task);
        TaskSummaryRow summary = new TaskSummaryRow();
        summary.setTotalGroups(4);
        summary.setPendingGroups(2);
        summary.setResolvedGroups(2);
        summary.setInitialReclaimableBytes(7000L);
        summary.setRemainingReclaimableBytes(1000L);
        when(dedupGroupMapper.selectTaskGroupSummary(77L)).thenReturn(summary);
        DashboardOverviewResponse resp = service.getOverview();
        assertThat(resp.generatedAt().getNano() % 1_000).isZero();
        DashboardOverviewResponse.DedupSummary dedup = resp.dedupSummary();
        LatestCompletedTask expectedTask = new LatestCompletedTask(
            77L, 9L, "主仓", DedupTaskStatus.COMPLETED, 12, 4, 7000, startedAt, finishedAt
        );
        assertThat(dedup).isEqualTo(new DedupSummary(false, expectedTask, 7000, 1000, 6000, 2, 2, 3, 9));
    }

    /** 验证历史查重任务的 scopeSourceId 未命中当前源映射时名称安全回退为 null */
    @Test
    void shouldFallbackScopeSourceNameToNullWhenSourceMissing() {
        when(dashboardOverviewMapper.selectSourceCapacities()).thenReturn(List.of());
        when(dashboardOverviewMapper.selectStorageStats()).thenReturn(new StorageStatsRow());
        when(dashboardOverviewMapper.selectDedupCleanStats()).thenReturn(null);
        when(dedupTaskMapper.countRunningTasks()).thenReturn(0L);
        Instant startedAt = Instant.parse("2026-12-30T08:00:00Z");
        Instant finishedAt = Instant.parse("2026-12-30T08:01:00Z");
        DedupTask task = new DedupTask();
        task.setId(88L);
        task.setScopeSourceId(404L);
        task.setStatus(DedupTaskStatus.COMPLETED);
        task.setScannedFiles(5);
        task.setDuplicateGroups(1);
        task.setReclaimableBytes(100L);
        task.setStartedAt(startedAt);
        task.setFinishedAt(finishedAt);
        when(dedupTaskMapper.selectLatestByStatus(DedupTaskStatus.COMPLETED)).thenReturn(task);
        when(dedupGroupMapper.selectTaskGroupSummary(88L)).thenReturn(null);
        LatestCompletedTask latest = service.getOverview().dedupSummary().latestCompletedTask();
        assertThat(latest).isNotNull();
        assertThat(latest.scopeSourceId()).isEqualTo(404L);
        assertThat(latest.scopeSourceName()).isNull();
    }

    private SourceCapacityRow sourceRow(Long id, String name, Long totalBytes, Long usedBytes, Long fileCount,
        Long fileBytes, Integer priorityWeight, HealthStatus healthStatus) {
        return new SourceCapacityRow(id, name, StorageType.LOCAL, priorityWeight, healthStatus, 15,
            Instant.parse("2026-12-30T00:00:00Z"), totalBytes, usedBytes, fileCount, fileBytes);
    }
}
