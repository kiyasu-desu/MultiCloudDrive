package com.multiclouddrive.dedup.support;

import com.multiclouddrive.dedup.model.HashLoadOutcome;
import com.multiclouddrive.source.entity.StorageSource;
import com.multiclouddrive.storage.model.HealthStatus;
import com.multiclouddrive.storage.model.StorageConfig;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 面向异构存储源的按需 L2 快哈希与 L3 全量 SHA-256 懒加载器
 */
public interface DedupHashLoader {

    /**
     * 单任务内同存储源连续 {@code 503} 熔断默认阈值
     */
    int DEFAULT_SOURCE_FAILURE_CIRCUIT_THRESHOLD = 2;

    /**
     * 确保目标物理对象具备 L2 快速预哈希（缺失时按 {@code <= 8 KB} 单流双算、{@code > 8 KB} 首尾 4 KB 分片计算并回写 DB）
     *
     * @param target  待加载的目标物理对象元数据
     * @param context 单次查重任务级上下文（隔离缓存与源级熔断状态）
     * @return 脱敏哈希加载结果
     * @throws IllegalArgumentException {@code target} 或 {@code context} 为空，或 {@code fileSize} 为负数时抛出
     */
    HashLoadOutcome ensureQuickHash(TargetObject target, LoadContext context);

    /**
     * 确保目标物理对象具备 L3 全量 SHA-256 哈希（校验实际字节数及已有 {@code quick_hash} 一致后回写 DB）
     *
     * @param target  待加载的目标物理对象元数据
     * @param context 单次查重任务级上下文（隔离缓存与源级熔断状态）
     * @return 脱敏哈希加载结果
     * @throws IllegalArgumentException {@code target} 或 {@code context} 为空，或 {@code fileSize} 为负数时抛出
     */
    HashLoadOutcome ensureSha256(TargetObject target, LoadContext context);

    /**
     * 待按需计算哈希的物理文件对象描述符
     *
     * @param fileObjectId      物理文件对象主键 ID
     * @param storageSourceId   所属存储源主键 ID
     * @param objectKey         存储源内相对对象键（严禁写入日志或告警摘要）
     * @param fileSize          数据库记录的文件字节大小
     * @param existingQuickHash 数据库已有快速预哈希（可为 {@code null}）
     * @param existingSha256    数据库已有全量 SHA-256 哈希（可为 {@code null}）
     */
    record TargetObject(
        Long fileObjectId,
        Long storageSourceId,
        String objectKey,
        long fileSize,
        String existingQuickHash,
        String existingSha256
    ) {

        /**
         * 覆写 {@code toString()} 屏蔽敏感 {@code objectKey}，防止误打印泄露物理路径
         *
         * @return 脱敏后的对象描述符字符串
         */
        @Override
        public String toString() {
            return "TargetObject{fileObjectId=" + fileObjectId
                + ", storageSourceId=" + storageSourceId
                + ", objectKey='******', fileSize=" + fileSize
                + ", hasQuickHash=" + (existingQuickHash != null && !existingQuickHash.isBlank())
                + ", hasSha256=" + (existingSha256 != null && !existingSha256.isBlank())
                + "}";
        }
    }

    /**
     * 单次查重任务级哈希加载上下文（缓存存储源元数据、解密配置及源级连续 {@code 503} 熔断计数）
     *
     * <p>每个查重任务应创建独立实例，避免跨任务污染熔断状态；本类不保证多线程并发安全，
     * 适用于单线程漏斗扫描执行器。
     */
    final class LoadContext {

        /**
         * 最小合法熔断阈值
         */
        private static final int MIN_CIRCUIT_THRESHOLD = 1;

        /**
         * 同任务内单存储源连续 {@code 503} 熔断阈值
         */
        private final int sourceFailureCircuitThreshold;

        /**
         * 已查询的存储源缓存（值允许为 {@code null}，用于避免重复查询不存在的源）
         */
        private final Map<Long, StorageSource> sourceCache = new HashMap<>();

        /**
         * 已解密的运行时存储配置缓存
         */
        private final Map<Long, StorageConfig> configCache = new HashMap<>();

        /**
         * 各存储源当前连续 {@code 503} / I/O 失败次数
         */
        private final Map<Long, Integer> consecutiveFailuresBySource = new HashMap<>();

        /**
         * 本任务内已触发熔断跳过的存储源 ID 集合
         */
        private final Set<Long> circuitOpenSourceIds = new HashSet<>();

        private LoadContext(int sourceFailureCircuitThreshold) {
            if (sourceFailureCircuitThreshold < MIN_CIRCUIT_THRESHOLD) {
                throw new IllegalArgumentException("存储源连续失败熔断阈值必须大于等于 1");
            }
            this.sourceFailureCircuitThreshold = sourceFailureCircuitThreshold;
        }

        /**
         * 使用默认熔断阈值（{@value #DEFAULT_SOURCE_FAILURE_CIRCUIT_THRESHOLD}）创建任务上下文
         *
         * @return 新的 {@link LoadContext} 实例
         */
        public static LoadContext withDefaultThreshold() {
            return new LoadContext(DEFAULT_SOURCE_FAILURE_CIRCUIT_THRESHOLD);
        }

        /**
         * 使用指定熔断阈值创建任务上下文
         *
         * @param sourceFailureCircuitThreshold 连续 {@code 503} 失败熔断阈值（必须大于等于 {@code 1}）
         * @return 新的 {@link LoadContext} 实例
         * @throws IllegalArgumentException 阈值小于 {@code 1} 时抛出
         */
        public static LoadContext withThreshold(int sourceFailureCircuitThreshold) {
            return new LoadContext(sourceFailureCircuitThreshold);
        }

        /**
         * 获取本上下文配置的连续失败熔断阈值
         *
         * @return 熔断阈值
         */
        public int getSourceFailureCircuitThreshold() {
            return sourceFailureCircuitThreshold;
        }

        /**
         * 判断指定存储源是否已在本任务内触发熔断
         *
         * @param storageSourceId 存储源主键 ID
         * @return 已熔断返回 {@code true}，否则返回 {@code false}
         */
        public boolean isCircuitOpen(Long storageSourceId) {
            return storageSourceId != null && circuitOpenSourceIds.contains(storageSourceId);
        }

        /**
         * 获取指定存储源当前的连续 {@code 503} 失败计数
         *
         * @param storageSourceId 存储源主键 ID
         * @return 连续失败次数（未记录时返回 {@code 0}）
         */
        public int getConsecutiveFailureCount(Long storageSourceId) {
            if (storageSourceId == null) {
                return 0;
            }
            return consecutiveFailuresBySource.getOrDefault(storageSourceId, 0);
        }

        /**
         * 判断上下文是否已缓存指定存储源查询结果（含 {@code null} 负缓存）
         *
         * @param storageSourceId 存储源主键 ID
         * @return 已缓存返回 {@code true}
         */
        public boolean hasCachedSource(Long storageSourceId) {
            return sourceCache.containsKey(storageSourceId);
        }

        /**
         * 获取上下文中缓存的存储源实体
         *
         * @param storageSourceId 存储源主键 ID
         * @return 缓存的存储源实体（不存在时返回 {@code null}）
         */
        public StorageSource getCachedSource(Long storageSourceId) {
            return sourceCache.get(storageSourceId);
        }

        /**
         * 缓存存储源查询结果
         *
         * @param storageSourceId 存储源主键 ID
         * @param source          查询结果（允许为 {@code null}）
         */
        public void cacheSource(Long storageSourceId, StorageSource source) {
            Objects.requireNonNull(storageSourceId, "存储源 ID 不能为空");
            sourceCache.put(storageSourceId, source);
        }

        /**
         * 获取缓存的已解密运行时存储配置
         *
         * @param storageSourceId 存储源主键 ID
         * @return 缓存的存储配置，未缓存时返回 {@code null}
         */
        public StorageConfig getCachedConfig(Long storageSourceId) {
            return configCache.get(storageSourceId);
        }

        /**
         * 缓存已解密的运行时存储配置
         *
         * @param storageSourceId 存储源主键 ID
         * @param config          解密后的存储配置
         */
        public void cacheConfig(Long storageSourceId, StorageConfig config) {
            Objects.requireNonNull(storageSourceId, "存储源 ID 不能为空");
            Objects.requireNonNull(config, "存储配置不能为空");
            configCache.put(storageSourceId, config);
        }

        /**
         * 若缓存中的存储源当前为 {@code ONLINE}，则同步标记为 {@code DEGRADED}
         *
         * @param storageSourceId 存储源主键 ID
         */
        public void markCachedSourceDegradedIfOnline(Long storageSourceId) {
            StorageSource cached = sourceCache.get(storageSourceId);
            if (cached != null && cached.getHealthStatus() == HealthStatus.ONLINE) {
                cached.setHealthStatus(HealthStatus.DEGRADED);
            }
        }

        /**
         * 记录指定存储源一次成功的远端读取，清零其连续 {@code 503} 失败计数
         *
         * @param storageSourceId 存储源主键 ID
         */
        public void recordRemoteReadSuccess(Long storageSourceId) {
            if (storageSourceId != null) {
                consecutiveFailuresBySource.remove(storageSourceId);
            }
        }

        /**
         * 记录指定存储源一次 {@code 503} 或读取 I/O 失败，达到阈值后打开源级熔断开关
         *
         * @param storageSourceId 存储源主键 ID
         * @return 若本次失败恰好触发或已处于熔断状态则返回 {@code true}
         */
        public boolean recordUnavailableFailure(Long storageSourceId) {
            if (storageSourceId == null) {
                return false;
            }
            int updatedCount = consecutiveFailuresBySource.merge(storageSourceId, 1, Integer::sum);
            if (updatedCount >= sourceFailureCircuitThreshold) {
                circuitOpenSourceIds.add(storageSourceId);
                return true;
            }
            return false;
        }
    }
}
