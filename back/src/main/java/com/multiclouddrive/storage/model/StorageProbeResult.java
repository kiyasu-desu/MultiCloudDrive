package com.multiclouddrive.storage.model;

/**
 * 异构存储源连通性与容量探活结果
 *
 * @param reachable  是否可达
 * @param status     健康状态
 * @param latencyMs  本次探活耗时（毫秒）
 * @param totalBytes 存储源总容量（字节），未知时可为 {@code null}
 * @param usedBytes  存储源已用容量（字节），未知时可为 {@code null}
 * @param message    探活说明或脱敏失败原因
 */
public record StorageProbeResult(
        Boolean reachable,
        HealthStatus status,
        Long latencyMs,
        Long totalBytes,
        Long usedBytes,
        String message
) {

    /**
     * 构造健康在线探活结果
     *
     * @param latencyMs  探活耗时（毫秒）
     * @param totalBytes 总容量（字节）
     * @param usedBytes  已用容量（字节）
     * @param message    说明消息
     * @return {@link HealthStatus#ONLINE} 探活结果
     */
    public static StorageProbeResult online(long latencyMs, Long totalBytes, Long usedBytes, String message) {
        return new StorageProbeResult(Boolean.TRUE, HealthStatus.ONLINE, latencyMs, totalBytes, usedBytes, message);
    }

    /**
     * 构造降级可用探活结果
     *
     * @param latencyMs  探活耗时（毫秒）
     * @param totalBytes 总容量（字节）
     * @param usedBytes  已用容量（字节）
     * @param message    说明消息
     * @return {@link HealthStatus#DEGRADED} 探活结果
     */
    public static StorageProbeResult degraded(long latencyMs, Long totalBytes, Long usedBytes, String message) {
        return new StorageProbeResult(Boolean.TRUE, HealthStatus.DEGRADED, latencyMs, totalBytes, usedBytes, message);
    }

    /**
     * 构造离线不可达探活结果
     *
     * @param latencyMs 探活耗时（毫秒）
     * @param message   脱敏失败原因
     * @return {@link HealthStatus#OFFLINE} 探活结果
     */
    public static StorageProbeResult offline(long latencyMs, String message) {
        return new StorageProbeResult(Boolean.FALSE, HealthStatus.OFFLINE, latencyMs, null, null, message);
    }

    /**
     * 根据耗时与降级阈值构造可达探活结果
     *
     * @param latencyMs                  探活耗时（毫秒）
     * @param degradedLatencyThresholdMs 降级延迟阈值（毫秒）
     * @param totalBytes                 总容量（字节）
     * @param usedBytes                  已用容量（字节）
     * @param message                    说明消息
     * @return 耗时超过阈值时返回 {@link HealthStatus#DEGRADED}，否则返回 {@link HealthStatus#ONLINE}
     */
    public static StorageProbeResult reachable(
            long latencyMs,
            int degradedLatencyThresholdMs,
            Long totalBytes,
            Long usedBytes,
            String message
    ) {
        if (latencyMs > degradedLatencyThresholdMs) {
            return degraded(latencyMs, totalBytes, usedBytes, message);
        }
        return online(latencyMs, totalBytes, usedBytes, message);
    }
}
