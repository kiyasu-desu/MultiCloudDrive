package com.multiclouddrive.source.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.multiclouddrive.common.api.ErrorCode;
import com.multiclouddrive.common.exception.BusinessException;
import com.multiclouddrive.config.SourceProbeProperties;
import com.multiclouddrive.source.dto.StorageProbeResponse;
import com.multiclouddrive.source.dto.StorageSourceSaveRequest;
import com.multiclouddrive.source.entity.StorageHealthLog;
import com.multiclouddrive.source.entity.StorageSource;
import com.multiclouddrive.source.mapper.StorageHealthLogMapper;
import com.multiclouddrive.source.mapper.StorageSourceMapper;
import com.multiclouddrive.source.service.StorageHealthService;
import com.multiclouddrive.source.service.StorageSourceService;
import com.multiclouddrive.storage.StorageAdapter;
import com.multiclouddrive.storage.StorageAdapterFactory;
import com.multiclouddrive.storage.StorageConfigCodec;
import com.multiclouddrive.storage.model.HealthStatus;
import com.multiclouddrive.storage.model.StorageConfig;
import com.multiclouddrive.storage.model.StorageProbeResult;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 存储源健康探活状态机、表单预检与定时巡检服务实现
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class StorageHealthServiceImpl implements StorageHealthService {

    /**
     * 合法主键 ID 最小值
     */
    private static final long MIN_VALID_ID = 1L;

    /**
     * 日志查询条数最小值
     */
    private static final int MIN_LOG_LIMIT = 1;

    /**
     * 零字节容量常量
     */
    private static final long ZERO_BYTES = 0L;

    /**
     * 零延迟常量（毫秒）
     */
    private static final long ZERO_LATENCY_MS = 0L;

    /**
     * 未影响任何数据库行的返回值
     */
    private static final int ZERO_AFFECTED_ROWS = 0;

    /**
     * 纳秒转毫秒换算因子
     */
    private static final long NANOS_PER_MILLISECOND = 1_000_000L;

    /**
     * 单次失败即判定离线阈值
     */
    private static final int SINGLE_FAILURE_THRESHOLD = 1;

    /**
     * 当前正在执行定时巡检的存储源 ID 集合，防止同源任务重入叠加
     */
    private final Set<Long> activeScheduledProbes = ConcurrentHashMap.newKeySet();

    /**
     * 存储源表 Mapper
     */
    private final StorageSourceMapper storageSourceMapper;

    /**
     * 健康采样日志表 Mapper
     */
    private final StorageHealthLogMapper storageHealthLogMapper;

    /**
     * 存储源配置管理服务
     */
    private final StorageSourceService storageSourceService;

    /**
     * 存储源配置加解密编解码器
     */
    private final StorageConfigCodec storageConfigCodec;

    /**
     * 异构存储适配器工厂
     */
    private final StorageAdapterFactory storageAdapterFactory;

    /**
     * 探活与巡检配置属性
     */
    private final SourceProbeProperties sourceProbeProperties;

    /**
     * 编程式短事务模板，避免网络 I/O 期间占用数据库连接
     */
    private final TransactionTemplate transactionTemplate;

    @Override
    public StorageProbeResponse testConnection(StorageSourceSaveRequest request, Long existingSourceId) {
        StorageConfig config = storageSourceService.resolveValidatedConfig(request, existingSourceId);
        StorageAdapter adapter = storageAdapterFactory.getAdapter(config.getSourceType());
        StorageProbeResult result = executeProbeSafely(adapter, config);
        HealthStatus probeStatus = normalizeProbeStatus(result);
        boolean reachable = probeStatus != HealthStatus.OFFLINE;
        long latencyMs = normalizeLatency(result.latencyMs());
        return new StorageProbeResponse(
            existingSourceId,
            reachable,
            probeStatus,
            probeStatus,
            latencyMs,
            result.totalBytes(),
            result.usedBytes(),
            result.message(),
            Instant.now()
        );
    }

    @Override
    public StorageProbeResponse probeSource(Long sourceId) {
        validateSourceId(sourceId);
        return executeSavedSourceProbe(sourceId, true);
    }

    @Override
    public int probeAllEnabledSources() {
        List<StorageSource> sources = storageSourceMapper.selectList(
            new LambdaQueryWrapper<StorageSource>()
                .ne(StorageSource::getHealthStatus, HealthStatus.DISABLED)
                .orderByAsc(StorageSource::getId)
        );
        int probedCount = 0;
        for (StorageSource source : sources) {
            Long sourceId = source.getId();
            if (sourceId == null || !activeScheduledProbes.add(sourceId)) {
                continue;
            }
            try {
                StorageProbeResponse response = executeSavedSourceProbe(sourceId, false);
                if (response != null) {
                    probedCount++;
                }
            } catch (RuntimeException ex) {
                log.warn("定时探活存储源失败: sourceId={}, errorType={}", sourceId, ex.getClass().getSimpleName());
            } finally {
                activeScheduledProbes.remove(sourceId);
            }
        }
        return probedCount;
    }

    @Override
    public List<StorageHealthLog> listRecentLogs(Long sourceId, Integer limit) {
        requireSource(sourceId);
        if (limit != null && limit < MIN_LOG_LIMIT) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "日志查询条数必须大于或等于 1");
        }
        int maxLimit = sourceProbeProperties.getMaxLogLimit();
        int requestedLimit = limit != null ? limit : sourceProbeProperties.getDefaultLogLimit();
        int effectiveLimit = Math.min(requestedLimit, maxLimit);
        return storageHealthLogMapper.selectRecentBySourceId(sourceId, effectiveLimit);
    }

    private StorageProbeResponse executeSavedSourceProbe(Long sourceId, boolean manual) {
        StorageSource snapshot = requireSourceForProbe(sourceId, manual);
        if (snapshot == null) {
            return null;
        }
        String snapshotEncryptedConfig = snapshot.getEncryptedConfig();
        String snapshotBasePath = snapshot.getBasePath();
        StorageConfig config = storageConfigCodec.decryptConfig(
            snapshot.getId(),
            snapshot.getSourceType(),
            snapshotBasePath,
            snapshotEncryptedConfig
        );
        StorageAdapter adapter = storageAdapterFactory.getAdapter(snapshot.getSourceType());
        StorageProbeResult result = executeProbeSafely(adapter, config);
        Instant probedAt = Instant.now();
        return transactionTemplate.execute(
            status -> persistProbeResult(
                sourceId,
                snapshotEncryptedConfig,
                snapshotBasePath,
                result,
                probedAt,
                manual
            )
        );
    }

    private StorageSource requireSourceForProbe(Long sourceId, boolean manual) {
        StorageSource source = storageSourceMapper.selectById(sourceId);
        if (source == null) {
            if (manual) {
                throw new BusinessException(ErrorCode.NOT_FOUND, "存储源不存在");
            }
            return null;
        }
        if (source.getHealthStatus() == HealthStatus.DISABLED) {
            if (manual) {
                throw new BusinessException(ErrorCode.CONFLICT, "存储源已停用，请先启用后再执行探活");
            }
            return null;
        }
        return source;
    }

    private StorageProbeResponse persistProbeResult(
        Long sourceId,
        String snapshotEncryptedConfig,
        String snapshotBasePath,
        StorageProbeResult result,
        Instant probedAt,
        boolean manual
    ) {
        StorageSource current = storageSourceMapper.selectById(sourceId);
        if (current == null) {
            return handleMissingOrChanged(manual, ErrorCode.NOT_FOUND, "存储源不存在");
        }
        if (current.getHealthStatus() == HealthStatus.DISABLED) {
            return handleMissingOrChanged(manual, ErrorCode.CONFLICT, "探活期间存储源已停用");
        }
        boolean configChanged = !Objects.equals(current.getEncryptedConfig(), snapshotEncryptedConfig)
            || !Objects.equals(current.getBasePath(), snapshotBasePath);
        if (configChanged) {
            return handleMissingOrChanged(manual, ErrorCode.CONFLICT, "探活期间存储源配置已变更，请重新探活");
        }

        HealthStatus probeStatus = normalizeProbeStatus(result);
        boolean reachable = probeStatus != HealthStatus.OFFLINE;
        HealthStatus nextStatus = resolveNextHealthStatus(sourceId, current.getHealthStatus(), probeStatus);
        long latencyMs = normalizeLatency(result.latencyMs());
        int clampedLatencyMs = (int) Math.min(Integer.MAX_VALUE, latencyMs);
        long nextTotalBytes = resolveNextTotalBytes(current, result, reachable);
        long nextUsedBytes = resolveNextUsedBytes(sourceId, current, result, reachable);

        LambdaUpdateWrapper<StorageSource> updateWrapper = new LambdaUpdateWrapper<StorageSource>()
            .eq(StorageSource::getId, sourceId)
            .ne(StorageSource::getHealthStatus, HealthStatus.DISABLED)
            .eq(StorageSource::getEncryptedConfig, snapshotEncryptedConfig)
            .eq(StorageSource::getBasePath, snapshotBasePath)
            .set(StorageSource::getHealthStatus, nextStatus)
            .set(StorageSource::getLastLatencyMs, clampedLatencyMs)
            .set(StorageSource::getLastProbedAt, probedAt)
            .set(StorageSource::getTotalBytes, nextTotalBytes)
            .set(StorageSource::getUsedBytes, nextUsedBytes)
            .set(StorageSource::getUpdatedAt, probedAt);

        int affected = storageSourceMapper.update(null, updateWrapper);
        if (affected == ZERO_AFFECTED_ROWS) {
            return handleMissingOrChanged(manual, ErrorCode.CONFLICT, "探活期间存储源状态或配置已变更，请重新探活");
        }

        StorageHealthLog healthLog = new StorageHealthLog();
        healthLog.setStorageSourceId(sourceId);
        healthLog.setProbeStatus(probeStatus);
        healthLog.setLatencyMs(clampedLatencyMs);
        healthLog.setUsedBytes(nextUsedBytes);
        healthLog.setSampledAt(probedAt);
        storageHealthLogMapper.insert(healthLog);

        log.info("存储源探活完成: sourceId={}, probeStatus={}, sourceStatus={}, latencyMs={}",
            sourceId, probeStatus, nextStatus, clampedLatencyMs);

        return new StorageProbeResponse(
            sourceId,
            reachable,
            probeStatus,
            nextStatus,
            latencyMs,
            nextTotalBytes,
            nextUsedBytes,
            result.message(),
            probedAt
        );
    }

    private StorageProbeResponse handleMissingOrChanged(boolean manual, ErrorCode errorCode, String message) {
        if (manual) {
            throw new BusinessException(errorCode, message);
        }
        return null;
    }

    private HealthStatus resolveNextHealthStatus(
        Long sourceId,
        HealthStatus currentStatus,
        HealthStatus probeStatus
    ) {
        if (probeStatus != HealthStatus.OFFLINE) {
            return probeStatus;
        }
        boolean alreadyUnverifiedOrOffline = currentStatus == HealthStatus.UNVERIFIED
            || currentStatus == HealthStatus.OFFLINE;
        if (alreadyUnverifiedOrOffline) {
            return HealthStatus.OFFLINE;
        }
        int threshold = sourceProbeProperties.getConsecutiveFailureThreshold();
        if (threshold <= SINGLE_FAILURE_THRESHOLD) {
            return HealthStatus.OFFLINE;
        }
        int requiredPriorFailures = threshold - 1;
        List<StorageHealthLog> recentLogs = storageHealthLogMapper.selectRecentBySourceId(
            sourceId, requiredPriorFailures
        );
        if (recentLogs.size() < requiredPriorFailures) {
            return HealthStatus.DEGRADED;
        }
        boolean allPriorOffline = recentLogs.stream()
            .allMatch(item -> item.getProbeStatus() == HealthStatus.OFFLINE);
        return allPriorOffline ? HealthStatus.OFFLINE : HealthStatus.DEGRADED;
    }

    private long resolveNextTotalBytes(StorageSource current, StorageProbeResult result, boolean reachable) {
        if (reachable && result.totalBytes() != null) {
            return Math.max(ZERO_BYTES, result.totalBytes());
        }
        return current.getTotalBytes() != null ? Math.max(ZERO_BYTES, current.getTotalBytes()) : ZERO_BYTES;
    }

    private long resolveNextUsedBytes(
        Long sourceId,
        StorageSource current,
        StorageProbeResult result,
        boolean reachable
    ) {
        if (!reachable) {
            return current.getUsedBytes() != null ? Math.max(ZERO_BYTES, current.getUsedBytes()) : ZERO_BYTES;
        }
        if (result.usedBytes() != null) {
            return Math.max(ZERO_BYTES, result.usedBytes());
        }
        return Math.max(ZERO_BYTES, storageSourceMapper.sumManagedFileBytes(sourceId));
    }

    private StorageProbeResult executeProbeSafely(StorageAdapter adapter, StorageConfig config) {
        long startNanos = System.nanoTime();
        try {
            StorageProbeResult result = adapter.probe(config);
            if (result == null) {
                return StorageProbeResult.offline(elapsedMillis(startNanos), "存储源探活未返回有效结果");
            }
            return result;
        } catch (RuntimeException ex) {
            log.warn("执行存储源探活异常: sourceType={}, errorType={}",
                config.getSourceType(), ex.getClass().getSimpleName());
            return StorageProbeResult.offline(elapsedMillis(startNanos), "存储源探活执行异常");
        }
    }

    private HealthStatus normalizeProbeStatus(StorageProbeResult result) {
        boolean reachable = Boolean.TRUE.equals(result.reachable());
        if (!reachable) {
            return HealthStatus.OFFLINE;
        }
        HealthStatus status = result.status();
        if (status == HealthStatus.DEGRADED) {
            return HealthStatus.DEGRADED;
        }
        if (status == HealthStatus.OFFLINE) {
            return HealthStatus.OFFLINE;
        }
        return HealthStatus.ONLINE;
    }

    private long normalizeLatency(Long rawLatencyMs) {
        return rawLatencyMs == null ? ZERO_LATENCY_MS : Math.max(ZERO_LATENCY_MS, rawLatencyMs);
    }

    private long elapsedMillis(long startNanos) {
        return Math.max(ZERO_LATENCY_MS, (System.nanoTime() - startNanos) / NANOS_PER_MILLISECOND);
    }

    private StorageSource requireSource(Long sourceId) {
        validateSourceId(sourceId);
        StorageSource source = storageSourceMapper.selectById(sourceId);
        if (source == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "存储源不存在");
        }
        return source;
    }

    private void validateSourceId(Long sourceId) {
        if (sourceId == null || sourceId < MIN_VALID_ID) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "存储源 ID 非法");
        }
    }
}
