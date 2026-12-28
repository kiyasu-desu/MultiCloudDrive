package com.multiclouddrive.vfs.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.multiclouddrive.common.api.ErrorCode;
import com.multiclouddrive.common.exception.BusinessException;
import com.multiclouddrive.config.VfsRouterProperties;
import com.multiclouddrive.source.entity.StorageSource;
import com.multiclouddrive.source.mapper.StorageSourceMapper;
import com.multiclouddrive.storage.model.HealthStatus;
import com.multiclouddrive.vfs.model.RouteDecision;
import com.multiclouddrive.vfs.service.StorageRouterService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/**
 * 基于剩余容量比例、优先级权重与探活延迟综合评分的智能写入路由服务实现
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class StorageRouterServiceImpl implements StorageRouterService {

    /**
     * 零字节容量下限常量
     */
    private static final long ZERO_BYTES = 0L;

    /**
     * 合法存储源主键 ID 最小值
     */
    private static final long MIN_VALID_SOURCE_ID = 1L;

    /**
     * 显式指定存储源时的候选数量
     */
    private static final int EXPLICIT_CANDIDATE_COUNT = 1;

    /**
     * 归一化得分最小值
     */
    private static final double MIN_SCORE = 0.0d;

    /**
     * 归一化得分最大值
     */
    private static final double MAX_SCORE = 1.0d;

    /**
     * 权重总和零值常量
     */
    private static final double ZERO_WEIGHT_SUM = 0.0d;

    /**
     * 综合路由评分小数保留位数（消除 IEEE-754 尾差，保障同分决胜稳定性）
     */
    private static final int SCORE_SCALE = 6;

    /**
     * 节点优先级权重最小值
     */
    private static final int MIN_PRIORITY_WEIGHT = 0;

    /**
     * 节点优先级权重缺失时的默认回退值
     */
    private static final int DEFAULT_PRIORITY_WEIGHT = 50;

    /**
     * 节点优先级权重归一化上限
     */
    private static final int MAX_PRIORITY_WEIGHT = 100;

    /**
     * 有效延迟毫秒数最小值
     */
    private static final int MIN_LATENCY_MS = 0;

    /**
     * 候选存储源确定性排序比较器：
     * 评分降序 -> 优先级权重降序 -> 有效延迟升序 -> 存储源 ID 升序
     */
    private static final Comparator<ScoredCandidate> CANDIDATE_COMPARATOR = Comparator
        .comparingDouble(ScoredCandidate::routeScore).reversed()
        .thenComparing(Comparator.comparingInt(ScoredCandidate::effectivePriorityWeight).reversed())
        .thenComparingInt(ScoredCandidate::effectiveLatencyMs)
        .thenComparing(candidate -> candidate.source().getId(), Comparator.nullsLast(Long::compareTo));

    /**
     * 存储源数据访问 Mapper
     */
    private final StorageSourceMapper storageSourceMapper;

    /**
     * 智能写入路由评分配置属性
     */
    private final VfsRouterProperties routerProperties;

    /**
     * {@inheritDoc}
     */
    @Override
    public RouteDecision selectTargetSource(long fileSize, Long requestedStorageSourceId) {
        if (fileSize < ZERO_BYTES) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "待上传文件大小不能为负数");
        }
        if (requestedStorageSourceId != null) {
            if (requestedStorageSourceId < MIN_VALID_SOURCE_ID) {
                throw new BusinessException(ErrorCode.BAD_REQUEST, "指定的存储源 ID 必须为正整数");
            }
            return selectExplicitSource(fileSize, requestedStorageSourceId);
        }
        return selectAutoSource(fileSize);
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public double calculateRouteScore(StorageSource source) {
        return evaluateCandidate(source).routeScore();
    }

    private RouteDecision selectExplicitSource(long fileSize, Long requestedStorageSourceId) {
        StorageSource source = storageSourceMapper.selectById(requestedStorageSourceId);
        if (source == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "指定的存储源不存在");
        }
        validateExplicitSourceStatus(source.getHealthStatus());
        if (!hasSufficientCapacity(source, fileSize)) {
            throw new BusinessException(ErrorCode.CONFLICT, "指定的存储源可用剩余容量不足，无法写入该文件");
        }
        ScoredCandidate scored = evaluateCandidate(source);
        log.info("显式指定写入存储源通过校验: sourceId={}, sourceName={}, sourceType={}, healthStatus={}, routeScore={}, fileSize={}",
            source.getId(), source.getName(), source.getSourceType(),
            source.getHealthStatus(), scored.routeScore(), fileSize);
        return new RouteDecision(
            source,
            scored.routeScore(),
            scored.capacityRatio(),
            scored.effectiveLatencyMs(),
            Boolean.FALSE,
            EXPLICIT_CANDIDATE_COUNT
        );
    }

    private RouteDecision selectAutoSource(long fileSize) {
        List<StorageSource> rawSources = storageSourceMapper.selectList(
            new LambdaQueryWrapper<StorageSource>()
                .eq(StorageSource::getHealthStatus, HealthStatus.ONLINE)
                .orderByAsc(StorageSource::getId)
        );
        int rawSize = rawSources != null ? rawSources.size() : 0;
        List<StorageSource> onlineSources = new ArrayList<>(rawSize);
        if (rawSources != null) {
            for (StorageSource source : rawSources) {
                if (source != null && source.getHealthStatus() == HealthStatus.ONLINE) {
                    onlineSources.add(source);
                }
            }
        }
        if (onlineSources.isEmpty()) {
            throw new BusinessException(
                ErrorCode.STORAGE_UNAVAILABLE,
                "当前没有处于 ONLINE 状态的可写入存储源，请先检查存储源连通性或启用可用节点"
            );
        }

        List<StorageSource> eligibleSources = new ArrayList<>(onlineSources.size());
        for (StorageSource source : onlineSources) {
            if (hasSufficientCapacity(source, fileSize)) {
                eligibleSources.add(source);
            }
        }
        if (eligibleSources.isEmpty()) {
            throw new BusinessException(ErrorCode.CONFLICT, "所有在线存储源剩余容量均不足，无法写入该文件");
        }

        ScoredCandidate best = null;
        for (StorageSource source : eligibleSources) {
            ScoredCandidate candidate = evaluateCandidate(source);
            if (best == null || CANDIDATE_COMPARATOR.compare(candidate, best) < 0) {
                best = candidate;
            }
        }

        StorageSource selected = best.source();
        log.info("智能写入路由选盘完成: sourceId={}, sourceName={}, sourceType={}, healthStatus={}, routeScore={}, candidateCount={}, fileSize={}",
            selected.getId(), selected.getName(), selected.getSourceType(),
            selected.getHealthStatus(), best.routeScore(), eligibleSources.size(), fileSize);
        return new RouteDecision(
            selected,
            best.routeScore(),
            best.capacityRatio(),
            best.effectiveLatencyMs(),
            Boolean.TRUE,
            eligibleSources.size()
        );
    }

    private void validateExplicitSourceStatus(HealthStatus status) {
        if (status == HealthStatus.ONLINE || status == HealthStatus.DEGRADED) {
            return;
        }
        if (status == HealthStatus.OFFLINE) {
            throw new BusinessException(ErrorCode.STORAGE_UNAVAILABLE, "指定的存储源当前离线不可用，无法写入");
        }
        if (status == HealthStatus.DISABLED) {
            throw new BusinessException(ErrorCode.CONFLICT, "指定的存储源已停用，无法写入");
        }
        if (status == HealthStatus.UNVERIFIED) {
            throw new BusinessException(ErrorCode.CONFLICT, "指定的存储源尚未完成连通性探活，请先执行探活验证");
        }
        throw new BusinessException(ErrorCode.CONFLICT, "指定的存储源状态异常，无法写入");
    }

    private boolean hasSufficientCapacity(StorageSource source, long fileSize) {
        long totalBytes = sanitizeNonNegativeLong(source.getTotalBytes());
        if (totalBytes == ZERO_BYTES) {
            return true;
        }
        long usedBytes = sanitizeNonNegativeLong(source.getUsedBytes());
        long remainingBytes = Math.max(ZERO_BYTES, totalBytes - usedBytes);
        return remainingBytes >= fileSize;
    }

    private ScoredCandidate evaluateCandidate(StorageSource source) {
        Objects.requireNonNull(source, "source must not be null");
        double capacityRatio = computeCapacityRatio(source);
        int effectivePriorityWeight = computeEffectivePriorityWeight(source);
        double priorityScore = clampUnit((double) effectivePriorityWeight / (double) MAX_PRIORITY_WEIGHT);
        int effectiveLatencyMs = computeEffectiveLatencyMs(source);
        double latencyScore = computeLatencyScore(effectiveLatencyMs);

        double w1 = routerProperties.getCapacityWeight();
        double w2 = routerProperties.getPriorityWeight();
        double w3 = routerProperties.getLatencyWeight();
        double weightSum = w1 + w2 + w3;
        if (weightSum <= ZERO_WEIGHT_SUM) {
            throw new IllegalStateException("路由评分权重之和必须大于 0");
        }

        double rawScore = (w1 * capacityRatio + w2 * priorityScore + w3 * latencyScore) / weightSum;
        double routeScore = roundScore(clampUnit(rawScore));
        return new ScoredCandidate(source, routeScore, capacityRatio, effectivePriorityWeight, effectiveLatencyMs);
    }

    private double computeCapacityRatio(StorageSource source) {
        long totalBytes = sanitizeNonNegativeLong(source.getTotalBytes());
        if (totalBytes == ZERO_BYTES) {
            return clampUnit(routerProperties.getUnknownCapacityRatio());
        }
        long usedBytes = sanitizeNonNegativeLong(source.getUsedBytes());
        long remainingBytes = Math.max(ZERO_BYTES, totalBytes - usedBytes);
        return clampUnit((double) remainingBytes / (double) totalBytes);
    }

    private int computeEffectivePriorityWeight(StorageSource source) {
        Integer rawWeight = source.getPriorityWeight();
        if (rawWeight == null) {
            return DEFAULT_PRIORITY_WEIGHT;
        }
        return Math.clamp(rawWeight, MIN_PRIORITY_WEIGHT, MAX_PRIORITY_WEIGHT);
    }

    private int computeEffectiveLatencyMs(StorageSource source) {
        Integer rawLatency = source.getLastLatencyMs();
        if (rawLatency == null) {
            return Math.max(MIN_LATENCY_MS, routerProperties.getDefaultLatencyMs());
        }
        return Math.max(MIN_LATENCY_MS, rawLatency);
    }

    private double computeLatencyScore(int effectiveLatencyMs) {
        int baselineMs = routerProperties.getLatencyBaselineMs();
        if (baselineMs <= MIN_LATENCY_MS) {
            throw new IllegalStateException("路由评分延迟基准值必须大于 0");
        }
        double normalizedPenalty = Math.min(MAX_SCORE, (double) effectiveLatencyMs / (double) baselineMs);
        return clampUnit(MAX_SCORE - normalizedPenalty);
    }

    private long sanitizeNonNegativeLong(Long value) {
        if (value == null || value < ZERO_BYTES) {
            return ZERO_BYTES;
        }
        return value;
    }

    private double clampUnit(double value) {
        if (Double.isNaN(value) || value <= MIN_SCORE) {
            return MIN_SCORE;
        }
        return Math.min(value, MAX_SCORE);
    }

    private double roundScore(double value) {
        return BigDecimal.valueOf(value)
            .setScale(SCORE_SCALE, RoundingMode.HALF_UP)
            .doubleValue();
    }

    /**
     * 候选存储源评分内部中间对象
     *
     * @param source                  存储源实体
     * @param routeScore              舍入后的综合评分
     * @param capacityRatio           归一化剩余容量比例
     * @param effectivePriorityWeight 归一化裁剪后的优先级权重
     * @param effectiveLatencyMs      参与计算的有效延迟（毫秒）
     */
    private record ScoredCandidate(
        StorageSource source,
        double routeScore,
        double capacityRatio,
        int effectivePriorityWeight,
        int effectiveLatencyMs
    ) {
    }
}
