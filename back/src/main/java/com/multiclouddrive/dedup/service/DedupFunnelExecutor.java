package com.multiclouddrive.dedup.service;

import com.multiclouddrive.dedup.entity.DedupTask;
import com.multiclouddrive.dedup.support.DedupHashLoader;

/**
 * 同步可测的跨源三级漏斗精确查重执行引擎（L1 大小初筛 → L2 快哈希过滤 → L3 全量 SHA-256 核验）
 */
public interface DedupFunnelExecutor {

    /**
     * 告警摘要默认最多保留的去重条目数
     */
    int DEFAULT_MAX_WARNING_ENTRIES = 20;

    /**
     * 使用默认执行参数运行指定查重任务
     *
     * @param taskId 处于 {@code RUNNING} 状态的查重任务主键 ID
     * @return 执行收敛后的最新查重任务记录
     */
    DedupTask executeTask(Long taskId);

    /**
     * 使用指定执行参数运行查重任务
     *
     * @param taskId  处于 {@code RUNNING} 状态的查重任务主键 ID
     * @param options 熔断阈值与告警摘要截断参数
     * @return 执行收敛后的最新查重任务记录
     */
    DedupTask executeTask(Long taskId, ExecutionOptions options);

    /**
     * 使用指定执行参数与期望扫描范围运行查重任务（防止空存储源被并发删除导致外键置空并静默升级为全库扫描）
     *
     * @param taskId                处于 {@code RUNNING} 状态的查重任务主键 ID
     * @param expectedScopeSourceId 触发时固化的可选目标存储源 ID（全库扫描时为 {@code null}）
     * @param options               熔断阈值与告警摘要截断参数
     * @return 执行收敛后的最新查重任务记录
     */
    DedupTask executeTask(Long taskId, Long expectedScopeSourceId, ExecutionOptions options);

    /**
     * 查重漏斗执行参数
     *
     * @param sourceFailureCircuitThreshold 单任务内同存储源连续 {@code 503} 熔断阈值（须 {@code >= 1}）
     * @param maxWarningEntries             告警摘要最多展示的去重条目数（须 {@code >= 1}）
     */
    record ExecutionOptions(int sourceFailureCircuitThreshold, int maxWarningEntries) {

        /**
         * 紧凑构造器，校验阈值合法性
         */
        public ExecutionOptions {
            if (sourceFailureCircuitThreshold < 1) {
                throw new IllegalArgumentException("存储源连续失败熔断阈值必须大于等于 1");
            }
            if (maxWarningEntries < 1) {
                throw new IllegalArgumentException("告警摘要最大条目数必须大于等于 1");
            }
        }

        /**
         * 构造默认执行参数
         *
         * @return 默认 {@link ExecutionOptions}
         */
        public static ExecutionOptions defaults() {
            return new ExecutionOptions(
                DedupHashLoader.DEFAULT_SOURCE_FAILURE_CIRCUIT_THRESHOLD,
                DEFAULT_MAX_WARNING_ENTRIES
            );
        }
    }
}
