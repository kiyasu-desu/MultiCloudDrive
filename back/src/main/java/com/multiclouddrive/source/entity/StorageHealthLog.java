package com.multiclouddrive.source.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.multiclouddrive.storage.model.HealthStatus;
import lombok.Data;

import java.time.Instant;

/**
 * 存储源健康与容量采样日志实体，对应数据库表 {@code storage_health_log}
 */
@Data
@TableName("storage_health_log")
public class StorageHealthLog {

    /**
     * 采样日志主键 ID
     */
    @TableId(type = IdType.AUTO)
    private Long id;

    /**
     * 被采样存储源 ID
     */
    private Long storageSourceId;

    /**
     * 本次探活状态（{@code ONLINE} / {@code DEGRADED} / {@code OFFLINE}）
     */
    private HealthStatus probeStatus;

    /**
     * 本次探活响应耗时（毫秒）
     */
    private Integer latencyMs;

    /**
     * 采样时刻已用空间（字节）
     */
    private Long usedBytes;

    /**
     * 采样时间戳
     */
    private Instant sampledAt;
}
