package com.multiclouddrive.dashboard.model;

import com.multiclouddrive.common.api.ErrorCode;
import com.multiclouddrive.common.exception.BusinessException;

import java.time.Duration;
import java.util.Locale;

/** 存储源健康与延迟趋势查询时间窗口枚举 */
public enum HealthTrendWindow {

    /** 最近 1 小时 */
    ONE_HOUR("1h", Duration.ofHours(1)),

    /** 最近 6 小时 */
    SIX_HOURS("6h", Duration.ofHours(6)),

    /** 最近 24 小时（默认） */
    TWENTY_FOUR_HOURS("24h", Duration.ofHours(24)),

    /** 最近 7 天 */
    SEVEN_DAYS("7d", Duration.ofDays(7)),

    /** 最近 30 天 */
    THIRTY_DAYS("30d", Duration.ofDays(30));

    /** 时间窗口查询编码 */
    private final String code;

    /** 时间窗口跨度 */
    private final Duration duration;
    HealthTrendWindow(String code, Duration duration) {
        this.code = code;
        this.duration = duration;
    }

    /**
     * 获取时间窗口查询编码
     *
     * @return 编码（{@code 1h}/{@code 6h}/{@code 24h}/{@code 7d}/{@code 30d}）
     */
    public String getCode() {
        return code;
    }

    /**
     * 获取时间窗口跨度
     *
     * @return 窗口时长
     */
    public Duration getDuration() {
        return duration;
    }

    /**
     * 解析时间窗口查询参数（缺省或空白回退 24h，忽略大小写与首尾空白）
     *
     * @param code 原始查询参数
     * @return 对应时间窗口枚举
     * @throws BusinessException 编码不受支持时抛出（错误码 {@link ErrorCode#BAD_REQUEST}）
     */
    public static HealthTrendWindow fromCode(String code) {
        if (code == null || code.isBlank()) {
            return TWENTY_FOUR_HOURS;
        }
        String normalized = code.trim().toLowerCase(Locale.ROOT);
        for (HealthTrendWindow window : values()) {
            if (window.code.equals(normalized)) {
                return window;
            }
        }
        throw new BusinessException(ErrorCode.BAD_REQUEST, "时间窗口仅支持 1h、6h、24h、7d 或 30d");
    }
}
