package com.multiclouddrive.config;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * 异构存储适配层基础配置属性
 */
@Data
@Validated
@ConfigurationProperties(prefix = "mcd.storage")
public class StorageProperties {

    /**
     * 默认流式传输缓冲区大小（64 KB）
     */
    public static final int DEFAULT_BUFFER_SIZE_BYTES = 64 * 1024;

    /**
     * 允许配置的最小流式传输缓冲区大小（4 KB）
     */
    public static final int MIN_BUFFER_SIZE_BYTES = 4 * 1024;

    /**
     * 默认外部存储连接超时时间（毫秒）
     */
    public static final int DEFAULT_CONNECT_TIMEOUT_MS = 5_000;

    /**
     * 默认外部存储读取超时时间（毫秒）
     */
    public static final int DEFAULT_READ_TIMEOUT_MS = 15_000;

    /**
     * 默认外部存储写入超时时间（毫秒）
     */
    public static final int DEFAULT_WRITE_TIMEOUT_MS = 30_000;

    /**
     * 默认探活降级延迟阈值（毫秒）
     */
    public static final int DEFAULT_DEGRADED_LATENCY_THRESHOLD_MS = 1_500;

    /**
     * 允许配置的最小超时或阈值时间（毫秒）
     */
    public static final int MIN_TIMEOUT_MS = 100;

    /**
     * 流式读写定长缓冲区大小（字节）
     */
    @NotNull(message = "流式传输缓冲区大小不能为空")
    @Min(value = MIN_BUFFER_SIZE_BYTES, message = "流式传输缓冲区大小不能小于 4096 字节")
    private Integer bufferSizeBytes = DEFAULT_BUFFER_SIZE_BYTES;

    /**
     * 外部存储连接超时时间（毫秒）
     */
    @NotNull(message = "连接超时时间不能为空")
    @Min(value = MIN_TIMEOUT_MS, message = "连接超时时间不能小于 100 毫秒")
    private Integer connectTimeoutMs = DEFAULT_CONNECT_TIMEOUT_MS;

    /**
     * 外部存储读取超时时间（毫秒）
     */
    @NotNull(message = "读取超时时间不能为空")
    @Min(value = MIN_TIMEOUT_MS, message = "读取超时时间不能小于 100 毫秒")
    private Integer readTimeoutMs = DEFAULT_READ_TIMEOUT_MS;

    /**
     * 外部存储写入超时时间（毫秒）
     */
    @NotNull(message = "写入超时时间不能为空")
    @Min(value = MIN_TIMEOUT_MS, message = "写入超时时间不能小于 100 毫秒")
    private Integer writeTimeoutMs = DEFAULT_WRITE_TIMEOUT_MS;

    /**
     * 探活结果判定为 {@code DEGRADED} 降级状态的延迟阈值（毫秒）
     */
    @NotNull(message = "探活降级延迟阈值不能为空")
    @Min(value = MIN_TIMEOUT_MS, message = "探活降级延迟阈值不能小于 100 毫秒")
    private Integer degradedLatencyThresholdMs = DEFAULT_DEGRADED_LATENCY_THRESHOLD_MS;
}
