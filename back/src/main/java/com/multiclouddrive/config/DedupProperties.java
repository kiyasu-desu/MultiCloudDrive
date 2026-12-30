package com.multiclouddrive.config;

import com.multiclouddrive.dedup.service.DedupFunnelExecutor;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * 跨源三级漏斗精确查重配置属性
 */
@Data
@Validated
@ConfigurationProperties(prefix = "mcd.dedup")
public class DedupProperties {

    /**
     * 查重异步扫描与漏斗执行相关参数
     */
    @Valid
    @NotNull(message = "查重扫描配置不能为空")
    private Scan scan = new Scan();

    /**
     * 转换为查重漏斗执行引擎所需的不可变参数对象
     *
     * @return 漏斗执行参数
     */
    public DedupFunnelExecutor.ExecutionOptions toExecutionOptions() {
        return new DedupFunnelExecutor.ExecutionOptions(
            scan.getSourceFailureCircuitThreshold(),
            scan.getMaxWarningEntries()
        );
    }

    /**
     * 查重异步扫描线程池与容错参数配置
     */
    @Data
    public static class Scan {

        /**
         * 线程池默认核心线程数
         */
        public static final int DEFAULT_CORE_POOL_SIZE = 1;

        /**
         * 线程池默认最大线程数
         */
        public static final int DEFAULT_MAX_POOL_SIZE = 1;

        /**
         * 线程池默认队列容量（容量 1 吸收单线程退出交接窗口，并发互斥由锁与数据库检查兜底）
         */
        public static final int DEFAULT_QUEUE_CAPACITY = 1;

        /**
         * 优雅停机默认等待在途任务完成秒数
         */
        public static final int DEFAULT_AWAIT_TERMINATION_SECONDS = 30;

        /**
         * 单任务内同存储源连续 503 默认熔断阈值
         */
        public static final int DEFAULT_SOURCE_FAILURE_CIRCUIT_THRESHOLD = 2;

        /**
         * 任务告警摘要默认最多保留的去重条目数
         */
        public static final int DEFAULT_MAX_WARNING_ENTRIES = 20;

        /**
         * 线程数允许最小值
         */
        private static final int MIN_POOL_SIZE = 1;

        /**
         * 线程数允许最大值
         */
        private static final int MAX_POOL_SIZE = 4;

        /**
         * 队列容量允许最小值
         */
        private static final int MIN_QUEUE_CAPACITY = 0;

        /**
         * 队列容量允许最大值
         */
        private static final int MAX_QUEUE_CAPACITY = 16;

        /**
         * 停机等待允许最小秒数
         */
        private static final int MIN_AWAIT_SECONDS = 1;

        /**
         * 停机等待允许最大秒数
         */
        private static final int MAX_AWAIT_SECONDS = 300;

        /**
         * 连续失败熔断阈值允许最小值
         */
        private static final int MIN_CIRCUIT_THRESHOLD = 1;

        /**
         * 连续失败熔断阈值允许最大值
         */
        private static final int MAX_CIRCUIT_THRESHOLD = 100;

        /**
         * 告警摘要条目允许最小值
         */
        private static final int MIN_WARNING_ENTRIES = 1;

        /**
         * 告警摘要条目允许最大值
         */
        private static final int MAX_WARNING_ENTRIES = 200;

        /**
         * 异步扫描线程池核心线程数
         */
        @NotNull(message = "查重核心线程数不能为空")
        @Min(value = MIN_POOL_SIZE, message = "查重核心线程数不能小于 1")
        @Max(value = MAX_POOL_SIZE, message = "查重核心线程数不能大于 4")
        private Integer corePoolSize = DEFAULT_CORE_POOL_SIZE;

        /**
         * 异步扫描线程池最大线程数
         */
        @NotNull(message = "查重最大线程数不能为空")
        @Min(value = MIN_POOL_SIZE, message = "查重最大线程数不能小于 1")
        @Max(value = MAX_POOL_SIZE, message = "查重最大线程数不能大于 4")
        private Integer maxPoolSize = DEFAULT_MAX_POOL_SIZE;

        /**
         * 异步扫描线程池有界队列容量
         */
        @NotNull(message = "查重队列容量不能为空")
        @Min(value = MIN_QUEUE_CAPACITY, message = "查重队列容量不能小于 0")
        @Max(value = MAX_QUEUE_CAPACITY, message = "查重队列容量不能大于 16")
        private Integer queueCapacity = DEFAULT_QUEUE_CAPACITY;

        /**
         * 停机时等待在途查重任务收尾的最大秒数
         */
        @NotNull(message = "查重停机等待秒数不能为空")
        @Min(value = MIN_AWAIT_SECONDS, message = "查重停机等待秒数不能小于 1")
        @Max(value = MAX_AWAIT_SECONDS, message = "查重停机等待秒数不能大于 300")
        private Integer awaitTerminationSeconds = DEFAULT_AWAIT_TERMINATION_SECONDS;

        /**
         * 单任务内同存储源连续触发 {@code 503} 多少次后熔断跳过该源剩余远端读取
         */
        @NotNull(message = "查重熔断阈值不能为空")
        @Min(value = MIN_CIRCUIT_THRESHOLD, message = "查重熔断阈值不能小于 1")
        @Max(value = MAX_CIRCUIT_THRESHOLD, message = "查重熔断阈值不能大于 100")
        private Integer sourceFailureCircuitThreshold = DEFAULT_SOURCE_FAILURE_CIRCUIT_THRESHOLD;

        /**
         * 写入任务 {@code error_message} 的告警摘要最大条目数
         */
        @NotNull(message = "告警摘要最大条目数不能为空")
        @Min(value = MIN_WARNING_ENTRIES, message = "告警摘要最大条目数不能小于 1")
        @Max(value = MAX_WARNING_ENTRIES, message = "告警摘要最大条目数不能大于 200")
        private Integer maxWarningEntries = DEFAULT_MAX_WARNING_ENTRIES;
    }
}
