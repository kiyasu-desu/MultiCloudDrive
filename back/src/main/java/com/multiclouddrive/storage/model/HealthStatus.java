package com.multiclouddrive.storage.model;

/**
 * 异构存储源健康状态枚举，取值与数据库 {@code storage_source.health_status} 约束一致
 */
public enum HealthStatus {

    /**
     * 新建后尚未完成首次探活
     */
    UNVERIFIED,

    /**
     * 健康在线且延迟处于正常范围
     */
    ONLINE,

    /**
     * 连通但延迟过高或出现偶发降级异常
     */
    DEGRADED,

    /**
     * 不可达或鉴权失败
     */
    OFFLINE,

    /**
     * 人工停用
     */
    DISABLED
}
