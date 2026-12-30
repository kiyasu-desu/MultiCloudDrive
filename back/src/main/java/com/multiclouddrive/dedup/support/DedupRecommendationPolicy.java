package com.multiclouddrive.dedup.support;

import com.multiclouddrive.storage.model.HealthStatus;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * 重复文件主版本推荐保留排序策略与按物理对象去重核算可释放空间工具类
 *
 * <p>推荐主版本确定性五级全序（越靠前越优先保留）：
 * <ol>
 *     <li>存储源健康度：{@code ONLINE > DEGRADED > UNVERIFIED > OFFLINE == DISABLED > null}</li>
 *     <li>存储源优先级权重降序（缺失时按默认权重 {@value #DEFAULT_PRIORITY_WEIGHT} 处理）</li>
 *     <li>逻辑路径深度升序（根目录直属文件优于深层备份路径）</li>
 *     <li>虚拟节点创建时间升序（空值排后）</li>
 *     <li>虚拟节点主键 ID 升序（空值排后）</li>
 * </ol>
 */
public final class DedupRecommendationPolicy {

    /**
     * 存储源优先级权重缺失时的默认回退值
     */
    public static final int DEFAULT_PRIORITY_WEIGHT = 50;

    /**
     * 健康度等级：{@code ONLINE}（最优）
     */
    private static final int HEALTH_RANK_ONLINE = 0;

    /**
     * 健康度等级：{@code DEGRADED}
     */
    private static final int HEALTH_RANK_DEGRADED = 1;

    /**
     * 健康度等级：{@code UNVERIFIED}
     */
    private static final int HEALTH_RANK_UNVERIFIED = 2;

    /**
     * 健康度等级：{@code OFFLINE} 与 {@code DISABLED}（不可用并列）
     */
    private static final int HEALTH_RANK_UNAVAILABLE = 3;

    /**
     * 健康度等级：未知或空值（最末）
     */
    private static final int HEALTH_RANK_UNKNOWN = 4;

    /**
     * 逻辑路径分隔符
     */
    private static final char PATH_SEPARATOR = '/';

    /**
     * 零字节常量
     */
    private static final long ZERO_BYTES = 0L;

    /**
     * 单物理对象计数阈值（不可释放额外空间）
     */
    private static final int SINGLE_OBJECT_COUNT = 1;

    /**
     * 冗余簇候选副本五级确定性全序比较器
     */
    private static final Comparator<Candidate> CANDIDATE_COMPARATOR = Comparator
        .comparingInt((Candidate candidate) -> resolveHealthRank(candidate.healthStatus()))
        .thenComparing(Comparator.comparingInt(
            (Candidate candidate) -> resolvePriorityWeight(candidate.priorityWeight())
        ).reversed())
        .thenComparingInt(candidate -> computePathDepth(candidate.logicalPath()))
        .thenComparing(Candidate::createdAt, Comparator.nullsLast(Comparator.naturalOrder()))
        .thenComparing(Candidate::virtualNodeId, Comparator.nullsLast(Comparator.naturalOrder()));

    /**
     * 工具类私有构造器，禁止实例化
     */
    private DedupRecommendationPolicy() {
    }

    /**
     * 获取推荐保留主版本五级确定性比较器
     *
     * @return 不可变比较器实例
     */
    public static Comparator<Candidate> candidateComparator() {
        return CANDIDATE_COMPARATOR;
    }

    /**
     * 将存储源健康状态映射为排序等级（数值越小越优先保留）
     *
     * @param healthStatus 存储源健康状态（允许为 {@code null}）
     * @return 排序等级整数
     */
    public static int resolveHealthRank(HealthStatus healthStatus) {
        if (healthStatus == null) {
            return HEALTH_RANK_UNKNOWN;
        }
        return switch (healthStatus) {
            case ONLINE -> HEALTH_RANK_ONLINE;
            case DEGRADED -> HEALTH_RANK_DEGRADED;
            case UNVERIFIED -> HEALTH_RANK_UNVERIFIED;
            case OFFLINE, DISABLED -> HEALTH_RANK_UNAVAILABLE;
        };
    }

    /**
     * 单遍扫描计算逻辑路径深度（忽略重复分隔符与尾随斜杠）
     *
     * @param logicalPath 虚拟节点完整逻辑路径
     * @return 路径层级数（{@code "/"} 返回 {@code 0}；空或空白路径返回 {@link Integer#MAX_VALUE}）
     */
    public static int computePathDepth(String logicalPath) {
        if (logicalPath == null || logicalPath.isBlank()) {
            return Integer.MAX_VALUE;
        }
        int depth = 0;
        boolean inSegment = false;
        int length = logicalPath.length();
        for (int i = 0; i < length; i++) {
            char ch = logicalPath.charAt(i);
            if (ch == PATH_SEPARATOR) {
                inSegment = false;
            } else if (!inSegment) {
                depth++;
                inSegment = true;
            }
        }
        return depth;
    }

    /**
     * 对候选副本集合按推荐保留全序排序，返回新的不可变列表（不修改入参集合）
     *
     * @param candidates 待排序的候选副本集合
     * @return 按推荐保留优先级从高到低排列的不可变列表
     * @throws IllegalArgumentException 集合中包含 {@code null} 元素时抛出
     */
    public static List<Candidate> sortCandidates(Collection<Candidate> candidates) {
        if (candidates == null || candidates.isEmpty()) {
            return List.of();
        }
        List<Candidate> sorted = new ArrayList<>(candidates.size());
        for (Candidate candidate : candidates) {
            if (candidate == null) {
                throw new IllegalArgumentException("候选副本元素不能为空");
            }
            sorted.add(candidate);
        }
        sorted.sort(CANDIDATE_COMPARATOR);
        return List.copyOf(sorted);
    }

    /**
     * 单遍扫描选出推荐保留的主版本副本
     *
     * @param candidates 候选副本集合
     * @return 最优主版本副本；集合为空或 {@code null} 时返回 {@link Optional#empty()}
     * @throws IllegalArgumentException 集合中包含 {@code null} 元素时抛出
     */
    public static Optional<Candidate> selectRecommended(Collection<Candidate> candidates) {
        if (candidates == null || candidates.isEmpty()) {
            return Optional.empty();
        }
        Candidate best = null;
        for (Candidate candidate : candidates) {
            if (candidate == null) {
                throw new IllegalArgumentException("候选副本元素不能为空");
            }
            if (best == null || CANDIDATE_COMPARATOR.compare(candidate, best) < 0) {
                best = candidate;
            }
        }
        return Optional.ofNullable(best);
    }

    /**
     * 按簇内去重后的物理对象数量核算可释放空间，避免同一 {@code file_object} 多引用虚增收益
     *
     * @param fileSize      单文件精确字节大小（须大于等于 {@code 0}）
     * @param fileObjectIds 簇内各成员对应的物理对象 ID 集合（忽略其中的 {@code null} 项）
     * @return {@code max(0, distinctFileObjectCount - 1) * fileSize} 字节数
     * @throws IllegalArgumentException {@code fileSize} 为负数时抛出
     * @throws ArithmeticException      计算结果超出 {@code long} 范围时抛出
     */
    public static long calculateReclaimableBytes(long fileSize, Collection<Long> fileObjectIds) {
        validateFileSize(fileSize);
        if (fileObjectIds == null || fileObjectIds.isEmpty() || fileSize == ZERO_BYTES) {
            return ZERO_BYTES;
        }
        Set<Long> distinctIds = HashSet.newHashSet(fileObjectIds.size());
        for (Long fileObjectId : fileObjectIds) {
            if (fileObjectId != null) {
                distinctIds.add(fileObjectId);
            }
        }
        return multiplyReclaimable(fileSize, distinctIds.size());
    }

    /**
     * 基于候选副本集合按去重物理对象数量核算可释放空间
     *
     * @param fileSize   单文件精确字节大小（须大于等于 {@code 0}）
     * @param candidates 冗余簇候选副本集合
     * @return 预计可释放字节数
     * @throws IllegalArgumentException {@code fileSize} 为负数或候选元素含 {@code null} 时抛出
     * @throws ArithmeticException      计算结果超出 {@code long} 范围时抛出
     */
    public static long calculateReclaimableBytesForCandidates(long fileSize, Collection<Candidate> candidates) {
        validateFileSize(fileSize);
        if (candidates == null || candidates.isEmpty()) {
            return ZERO_BYTES;
        }
        List<Long> fileObjectIds = new ArrayList<>(candidates.size());
        for (Candidate candidate : candidates) {
            if (candidate == null) {
                throw new IllegalArgumentException("候选副本元素不能为空");
            }
            fileObjectIds.add(candidate.fileObjectId());
        }
        return calculateReclaimableBytes(fileSize, fileObjectIds);
    }

    private static int resolvePriorityWeight(Integer priorityWeight) {
        return priorityWeight == null ? DEFAULT_PRIORITY_WEIGHT : priorityWeight;
    }

    private static void validateFileSize(long fileSize) {
        if (fileSize < ZERO_BYTES) {
            throw new IllegalArgumentException("文件大小不能为负数");
        }
    }

    private static long multiplyReclaimable(long fileSize, int distinctObjectCount) {
        if (distinctObjectCount <= SINGLE_OBJECT_COUNT || fileSize == ZERO_BYTES) {
            return ZERO_BYTES;
        }
        return Math.multiplyExact((long) (distinctObjectCount - SINGLE_OBJECT_COUNT), fileSize);
    }

    /**
     * 参与主版本推荐与释放空间核算的不可变候选副本投影
     *
     * @param virtualNodeId  虚拟文件节点 ID
     * @param fileObjectId   物理文件对象 ID
     * @param logicalPath    虚拟文件完整逻辑路径
     * @param createdAt      虚拟节点创建时间
     * @param healthStatus   所属存储源健康状态
     * @param priorityWeight 所属存储源优先级权重
     */
    public record Candidate(
        Long virtualNodeId,
        Long fileObjectId,
        String logicalPath,
        Instant createdAt,
        HealthStatus healthStatus,
        Integer priorityWeight
    ) {
    }
}
