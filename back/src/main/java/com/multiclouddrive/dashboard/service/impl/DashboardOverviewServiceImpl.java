package com.multiclouddrive.dashboard.service.impl;

import com.multiclouddrive.dashboard.dto.DashboardOverviewResponse;
import com.multiclouddrive.dashboard.dto.DashboardOverviewResponse.CapacitySummary;
import com.multiclouddrive.dashboard.dto.DashboardOverviewResponse.DedupSummary;
import com.multiclouddrive.dashboard.dto.DashboardOverviewResponse.HealthCounts;
import com.multiclouddrive.dashboard.dto.DashboardOverviewResponse.LatestCompletedTask;
import com.multiclouddrive.dashboard.dto.DashboardOverviewResponse.SourceCapacity;
import com.multiclouddrive.dashboard.dto.DashboardOverviewResponse.StorageStats;
import com.multiclouddrive.dashboard.mapper.DashboardOverviewMapper;
import com.multiclouddrive.dashboard.mapper.DashboardOverviewMapper.DedupCleanStatsRow;
import com.multiclouddrive.dashboard.mapper.DashboardOverviewMapper.SourceCapacityRow;
import com.multiclouddrive.dashboard.mapper.DashboardOverviewMapper.StorageStatsRow;
import com.multiclouddrive.dashboard.service.DashboardOverviewService;
import com.multiclouddrive.dedup.entity.DedupTask;
import com.multiclouddrive.dedup.mapper.DedupGroupMapper;
import com.multiclouddrive.dedup.mapper.DedupGroupMapper.TaskSummaryRow;
import com.multiclouddrive.dedup.mapper.DedupTaskMapper;
import com.multiclouddrive.dedup.model.DedupTaskStatus;
import com.multiclouddrive.storage.model.HealthStatus;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 多云全景监控总览聚合查询服务实现（只读 {@code REPEATABLE_READ} 快照，保障多方统计口径一致）
 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class DashboardOverviewServiceImpl implements DashboardOverviewService {
    /** 零值常量 */
    private static final long ZERO = 0L;
    /** 百分比换算系数 */
    private static final double PERCENT_FACTOR = 100.0D;
    /** 使用率下限 */
    private static final double MIN_PERCENT = 0.0D;
    /** 使用率上限 */
    private static final double MAX_PERCENT = 100.0D;
    /** 使用率保留 1 位小数时的舍入倍率 */
    private static final double PERCENT_ROUNDING_FACTOR = 10.0D;
    /** 监控看板聚合 Mapper */
    private final DashboardOverviewMapper dashboardOverviewMapper;
    /** 查重任务表 Mapper */
    private final DedupTaskMapper dedupTaskMapper;
    /** 冗余簇表 Mapper */
    private final DedupGroupMapper dedupGroupMapper;

    @Override
    public DashboardOverviewResponse getOverview() {
        Instant generatedAt = Instant.now().truncatedTo(ChronoUnit.MICROS);
        List<SourceCapacityRow> rows = dashboardOverviewMapper.selectSourceCapacities();
        List<SourceCapacity> sources = new ArrayList<>(rows == null ? 0 : rows.size());
        Map<Long, String> sourceNameById = HashMap.newHashMap(rows == null ? 0 : rows.size());
        long knownTotal = ZERO;
        long knownUsed = ZERO;
        long totalUsed = ZERO;
        long totalManaged = ZERO;
        long unknownCapacityCount = ZERO;
        long online = ZERO;
        long degraded = ZERO;
        long offline = ZERO;
        long unverified = ZERO;
        long disabled = ZERO;
        long totalSources = ZERO;
        if (rows != null) {
            for (SourceCapacityRow row : rows) {
                if (row == null) {
                    continue;
                }
                SourceCapacity capacity = toSourceCapacity(row);
                sources.add(capacity);
                if (row.getId() != null) {
                    sourceNameById.put(row.getId(), row.getName());
                }
                totalSources++;
                totalUsed += capacity.usedBytes();
                totalManaged += capacity.managedFileBytes();
                if (Boolean.TRUE.equals(capacity.capacityKnown())) {
                    knownTotal += capacity.totalBytes();
                    knownUsed += capacity.usedBytes();
                } else {
                    unknownCapacityCount++;
                }
                HealthStatus healthStatus = row.getHealthStatus();
                if (healthStatus == null) {
                    continue;
                }
                switch (healthStatus) {
                    case ONLINE -> online++;
                    case DEGRADED -> degraded++;
                    case OFFLINE -> offline++;
                    case UNVERIFIED -> unverified++;
                    case DISABLED -> disabled++;
                }
            }
        }
        CapacitySummary capacitySummary = new CapacitySummary(
            knownTotal, knownUsed, totalUsed, totalManaged, computeUsagePercent(knownUsed, knownTotal),
            unknownCapacityCount
        );
        HealthCounts healthCounts = new HealthCounts(online, degraded, offline, unverified, disabled, totalSources);
        StorageStats storageStats = toStorageStats(dashboardOverviewMapper.selectStorageStats());
        DedupSummary dedupSummary = buildDedupSummary(sourceNameById);
        return new DashboardOverviewResponse(
            generatedAt, capacitySummary, healthCounts, storageStats, dedupSummary, List.copyOf(sources)
        );
    }

    private SourceCapacity toSourceCapacity(SourceCapacityRow row) {
        long totalBytes = row.getTotalBytes() != null ? row.getTotalBytes() : ZERO;
        long usedBytes = row.getUsedBytes() != null ? row.getUsedBytes() : ZERO;
        boolean capacityKnown = totalBytes > ZERO;
        Double usagePercent = capacityKnown ? computeUsagePercent(usedBytes, totalBytes) : null;
        boolean overQuota = capacityKnown && usedBytes > totalBytes;
        return new SourceCapacity(
            row.getId(),
            row.getName(),
            row.getSourceType(),
            row.getPriorityWeight(),
            row.getHealthStatus(),
            row.getLastLatencyMs(),
            row.getLastProbedAt(),
            totalBytes,
            usedBytes,
            row.getManagedFileCount() != null ? row.getManagedFileCount() : ZERO,
            row.getManagedFileBytes() != null ? row.getManagedFileBytes() : ZERO,
            capacityKnown,
            usagePercent,
            overQuota
        );
    }

    private StorageStats toStorageStats(StorageStatsRow row) {
        if (row == null) {
            return new StorageStats(ZERO, ZERO, ZERO, ZERO, ZERO, ZERO);
        }
        return new StorageStats(
            numberOrZero(row.getActiveFileCount()),
            numberOrZero(row.getActiveDirectoryCount()),
            numberOrZero(row.getPhysicalObjectCount()),
            numberOrZero(row.getRecycledTopLevelCount()),
            numberOrZero(row.getRecycledFileCount()),
            numberOrZero(row.getRecycledBytes())
        );
    }

    private DedupSummary buildDedupSummary(Map<Long, String> sourceNameById) {
        boolean hasRunningTask = dedupTaskMapper.countRunningTasks() > ZERO;
        DedupTask latestTask = dedupTaskMapper.selectLatestByStatus(DedupTaskStatus.COMPLETED);
        LatestCompletedTask latestBrief = null;
        long initialReclaimable = ZERO;
        long remainingReclaimable = ZERO;
        long pendingGroups = ZERO;
        long resolvedGroups = ZERO;
        if (latestTask != null) {
            String scopeSourceName = latestTask.getScopeSourceId() == null
                ? null : sourceNameById.get(latestTask.getScopeSourceId());
            latestBrief = new LatestCompletedTask(
                latestTask.getId(),
                latestTask.getScopeSourceId(),
                scopeSourceName,
                latestTask.getStatus(),
                numberOrZero(latestTask.getScannedFiles()),
                numberOrZero(latestTask.getDuplicateGroups()),
                latestTask.getReclaimableBytes() != null ? latestTask.getReclaimableBytes() : ZERO,
                latestTask.getStartedAt(),
                latestTask.getFinishedAt()
            );
            if (latestTask.getId() != null) {
                TaskSummaryRow summary = dedupGroupMapper.selectTaskGroupSummary(latestTask.getId());
                if (summary != null) {
                    initialReclaimable = numberOrZero(summary.getInitialReclaimableBytes());
                    remainingReclaimable = numberOrZero(summary.getRemainingReclaimableBytes());
                    pendingGroups = summary.getPendingGroups() != null ? summary.getPendingGroups() : ZERO;
                    resolvedGroups = summary.getResolvedGroups() != null ? summary.getResolvedGroups() : ZERO;
                }
            }
        }
        long resolvedReclaimable = Math.max(ZERO, initialReclaimable - remainingReclaimable);
        DedupCleanStatsRow cleanStats = dashboardOverviewMapper.selectDedupCleanStats();
        long cleanBatchCount = cleanStats != null ? numberOrZero(cleanStats.getCleanBatchCount()) : ZERO;
        long cleanItemCount = cleanStats != null ? numberOrZero(cleanStats.getCleanItemCount()) : ZERO;
        return new DedupSummary(
            hasRunningTask,
            latestBrief,
            initialReclaimable,
            remainingReclaimable,
            resolvedReclaimable,
            pendingGroups,
            resolvedGroups,
            cleanBatchCount,
            cleanItemCount
        );
    }

    private Double computeUsagePercent(long usedBytes, long totalBytes) {
        if (totalBytes <= ZERO) {
            return null;
        }
        double raw = ((double) usedBytes / (double) totalBytes) * PERCENT_FACTOR;
        double clamped = Math.min(MAX_PERCENT, Math.max(MIN_PERCENT, raw));
        return Math.round(clamped * PERCENT_ROUNDING_FACTOR) / PERCENT_ROUNDING_FACTOR;
    }

    private long numberOrZero(Number value) {
        return value == null ? ZERO : value.longValue();
    }
}
