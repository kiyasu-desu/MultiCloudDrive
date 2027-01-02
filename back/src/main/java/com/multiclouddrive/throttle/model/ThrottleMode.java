package com.multiclouddrive.throttle.model;

/**
 * 全局带宽限流运行模式枚举
 */
public enum ThrottleMode {

    /**
     * 全速模式，不施加带宽速率上限
     */
    FULL_SPEED,

    /**
     * 安静模式，采用配置预设的上下行限速阈值
     */
    QUIET,

    /**
     * 自定义模式，采用用户设定的上下行限速阈值
     */
    CUSTOM
}
