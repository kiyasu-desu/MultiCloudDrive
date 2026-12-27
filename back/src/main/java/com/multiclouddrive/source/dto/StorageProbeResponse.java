package com.multiclouddrive.source.dto;

import com.multiclouddrive.storage.model.HealthStatus;

import java.time.Instant;

/**
 * 存储源连通性与健康探活响应对象
 *
 * @param sourceId           存储源主键 ID，新建存储源表单预检时为 {@code null}，编辑态预检与已保存源探活时为对应存储源 ID
 * @param reachable          本次探活是否可达
 * @param probeStatus        本次探活结果状态（{@code ONLINE} / {@code DEGRADED} / {@code OFFLINE}）
 * @param sourceHealthStatus 经状态机判定后的存储源最终聚合状态，表单预检时与 {@code probeStatus} 一致
 * @param latencyMs          本次探活响应耗时（毫秒）
 * @param totalBytes         存储源总容量（字节），未知时可为 {@code null}
 * @param usedBytes          存储源已用容量（字节），未知时可为 {@code null}
 * @param message            探活说明或脱敏失败原因
 * @param probedAt           本次探活时间戳
 */
public record StorageProbeResponse(
        Long sourceId,
        Boolean reachable,
        HealthStatus probeStatus,
        HealthStatus sourceHealthStatus,
        Long latencyMs,
        Long totalBytes,
        Long usedBytes,
        String message,
        Instant probedAt
) {
}
