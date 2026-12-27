package com.multiclouddrive.config;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * 存储源健康探活与定时巡检配置属性
 */
@Data
@Validated
@ConfigurationProperties(prefix = "mcd.source.probe")
public class SourceProbeProperties {

    /**
     * 默认定时巡检周期（毫秒，5 分钟）
     */
    public static final long DEFAULT_INTERVAL_MS = 300_000L;

    /**
     * 允许配置的最小定时巡检周期（毫秒）
     */
    public static final long MIN_INTERVAL_MS = 5_000L;

    /**
     * 默认定时巡检启动延迟（毫秒，30 秒）
     */
    public static final long DEFAULT_INITIAL_DELAY_MS = 30_000L;

    /**
     * 允许配置的最小启动延迟（毫秒）
     */
    public static final long MIN_INITIAL_DELAY_MS = 0L;

    /**
     * 默认连续探活失败转离线阈值
     */
    public static final int DEFAULT_CONSECUTIVE_FAILURE_THRESHOLD = 2;

    /**
     * 允许配置的最小连续失败阈值
     */
    public static final int MIN_CONSECUTIVE_FAILURE_THRESHOLD = 1;

    /**
     * 默认查询健康采样日志条数
     */
    public static final int DEFAULT_LOG_LIMIT = 20;

    /**
     * 健康采样日志查询条数最小值
     */
    public static final int MIN_LOG_LIMIT = 1;

    /**
     * 默认健康采样日志单次最大查询条数
     */
    public static final int DEFAULT_MAX_LOG_LIMIT = 100;

    /**
     * 允许配置的最大健康采样日志查询条数上限
     */
    public static final int MAX_ALLOWED_LOG_LIMIT = 500;

    /**
     * 默认定时探活调度线程池大小
     */
    public static final int DEFAULT_POOL_SIZE = 1;

    /**
     * 调度线程池最小线程数
     */
    public static final int MIN_POOL_SIZE = 1;

    /**
     * 调度线程池最大线程数
     */
    public static final int MAX_POOL_SIZE = 8;

    /**
     * 是否启用后台周期性健康探活任务
     */
    @NotNull(message = "探活开关不能为空")
    private Boolean enabled = Boolean.TRUE;

    /**
     * 定时巡检执行周期（毫秒）
     */
    @NotNull(message = "探活周期不能为空")
    @Min(value = MIN_INTERVAL_MS, message = "探活周期不能小于 5000 毫秒")
    private Long intervalMs = DEFAULT_INTERVAL_MS;

    /**
     * 定时巡检首次执行延迟（毫秒）
     */
    @NotNull(message = "探活首次延迟不能为空")
    @Min(value = MIN_INITIAL_DELAY_MS, message = "探活首次延迟不能小于 0 毫秒")
    private Long initialDelayMs = DEFAULT_INITIAL_DELAY_MS;

    /**
     * 在线或降级节点连续探活失败多少次后切换为 {@code OFFLINE}
     */
    @NotNull(message = "连续失败阈值不能为空")
    @Min(value = MIN_CONSECUTIVE_FAILURE_THRESHOLD, message = "连续失败阈值不能小于 1")
    private Integer consecutiveFailureThreshold = DEFAULT_CONSECUTIVE_FAILURE_THRESHOLD;

    /**
     * 查询健康采样日志时的默认条数
     */
    @NotNull(message = "默认日志查询条数不能为空")
    @Min(value = MIN_LOG_LIMIT, message = "默认日志查询条数不能小于 1")
    @Max(value = MAX_ALLOWED_LOG_LIMIT, message = "默认日志查询条数不能大于 500")
    private Integer defaultLogLimit = DEFAULT_LOG_LIMIT;

    /**
     * 查询健康采样日志时允许的单次最大条数
     */
    @NotNull(message = "最大日志查询条数不能为空")
    @Min(value = MIN_LOG_LIMIT, message = "最大日志查询条数不能小于 1")
    @Max(value = MAX_ALLOWED_LOG_LIMIT, message = "最大日志查询条数不能大于 500")
    private Integer maxLogLimit = DEFAULT_MAX_LOG_LIMIT;

    /**
     * 定时探活调度线程池核心线程数
     */
    @NotNull(message = "探活调度线程数不能为空")
    @Min(value = MIN_POOL_SIZE, message = "探活调度线程数不能小于 1")
    @Max(value = MAX_POOL_SIZE, message = "探活调度线程数不能大于 8")
    private Integer poolSize = DEFAULT_POOL_SIZE;
}
