package com.multiclouddrive.source.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.multiclouddrive.storage.model.HealthStatus;
import com.multiclouddrive.storage.model.StorageType;
import lombok.Data;
import lombok.ToString;

import java.time.Instant;

/**
 * 异构存储源配置与状态实体，对应数据库表 {@code storage_source}
 */
@Data
@ToString(exclude = "encryptedConfig")
@TableName("storage_source")
public class StorageSource {

    /**
     * 主键 ID
     */
    @TableId(type = IdType.AUTO)
    private Long id;

    /**
     * 存储源展示名称（全局唯一）
     */
    private String name;

    /**
     * 存储源适配器类型
     */
    private StorageType sourceType;

    /**
     * 基准挂载根路径或对象前缀
     */
    private String basePath;

    /**
     * AES-256-GCM 密文存储的端点与认证凭据 JSON
     */
    private String encryptedConfig;

    /**
     * 存储源总容量（字节）
     */
    private Long totalBytes;

    /**
     * 存储源已使用容量（字节）
     */
    private Long usedBytes;

    /**
     * 智能写入路由优先级权重（1～100）
     */
    private Integer priorityWeight;

    /**
     * 节点健康状态
     */
    private HealthStatus healthStatus;

    /**
     * 最近一次探活耗时（毫秒）
     */
    private Integer lastLatencyMs;

    /**
     * 最近一次探活时间
     */
    private Instant lastProbedAt;

    /**
     * 创建时间
     */
    private Instant createdAt;

    /**
     * 更新时间
     */
    private Instant updatedAt;
}
