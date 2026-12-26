package com.multiclouddrive.source.dto;

import com.multiclouddrive.storage.model.HealthStatus;
import com.multiclouddrive.storage.model.StorageType;

import java.time.Instant;

/**
 * 异构存储源脱敏响应视图对象
 *
 * @param id                  存储源主键 ID
 * @param name                存储源展示名称
 * @param sourceType          存储源类型
 * @param basePath            基准挂载路径或对象前缀
 * @param totalBytes          存储源总容量（字节）
 * @param usedBytes           存储源已用容量（字节）
 * @param quotaBytes          可选逻辑配额上限（字节）
 * @param priorityWeight      写入路由优先级权重
 * @param healthStatus        节点健康状态
 * @param lastLatencyMs       最近一次探活耗时（毫秒）
 * @param lastProbedAt        最近一次探活时间
 * @param createdAt           创建时间
 * @param updatedAt           更新时间
 * @param endpoint            脱敏后的远端服务端点 URL
 * @param region              对象存储区域标识
 * @param bucket              对象存储桶名称
 * @param maskedAccessKey     脱敏后的 AccessKey
 * @param pathStyleAccess     是否启用 Path-Style 访问模式
 * @param username            WebDAV 认证用户名
 * @param secretKeyConfigured 是否已配置 SecretKey
 * @param passwordConfigured  是否已配置 WebDAV 密码
 */
public record StorageSourceResponse(
    Long id,
    String name,
    StorageType sourceType,
    String basePath,
    Long totalBytes,
    Long usedBytes,
    Long quotaBytes,
    Integer priorityWeight,
    HealthStatus healthStatus,
    Integer lastLatencyMs,
    Instant lastProbedAt,
    Instant createdAt,
    Instant updatedAt,
    String endpoint,
    String region,
    String bucket,
    String maskedAccessKey,
    Boolean pathStyleAccess,
    String username,
    Boolean secretKeyConfigured,
    Boolean passwordConfigured
) {
}
