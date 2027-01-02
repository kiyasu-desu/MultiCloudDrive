package com.multiclouddrive.throttle.model;

import java.time.Instant;
import java.util.Objects;

/**
 * 当前生效的全局带宽限流策略快照
 *
 * @param mode                            当前限流模式，不能为空
 * @param effectiveUploadLimitBytesPerSec 当前实际生效的上行限速（字节/秒），{@code 0} 表示不限速
 * @param effectiveDownloadLimitBytesPerSec 当前实际生效的下行限速（字节/秒），{@code 0} 表示不限速
 * @param customUploadLimitBytesPerSec    用户配置的上行自定义限速（字节/秒），{@code 0} 表示不限速
 * @param customDownloadLimitBytesPerSec  用户配置的下行自定义限速（字节/秒），{@code 0} 表示不限速
 * @param applyToLocal                    是否对本地存储源生效，不能为空
 * @param updatedAt                       策略最后更新时间（UTC），不能为空
 */
public record ThrottlePolicy(
        ThrottleMode mode,
        long effectiveUploadLimitBytesPerSec,
        long effectiveDownloadLimitBytesPerSec,
        long customUploadLimitBytesPerSec,
        long customDownloadLimitBytesPerSec,
        Boolean applyToLocal,
        Instant updatedAt
) {

    /**
     * 速率字段允许最小值（0 表示不限速）
     */
    private static final long MIN_RATE_BYTES_PER_SEC = 0L;

    /**
     * 紧凑构造器，校验必选属性非空且所有速率字段非负
     */
    public ThrottlePolicy {
        Objects.requireNonNull(mode, "限流模式不能为空");
        Objects.requireNonNull(applyToLocal, "本地存储限流开关不能为空");
        Objects.requireNonNull(updatedAt, "策略更新时间不能为空");
        requireNonNegative(effectiveUploadLimitBytesPerSec, "effectiveUploadLimitBytesPerSec");
        requireNonNegative(effectiveDownloadLimitBytesPerSec, "effectiveDownloadLimitBytesPerSec");
        requireNonNegative(customUploadLimitBytesPerSec, "customUploadLimitBytesPerSec");
        requireNonNegative(customDownloadLimitBytesPerSec, "customDownloadLimitBytesPerSec");
    }

    /**
     * 校验速率值不小于 {@code 0}
     *
     * @param value     待校验速率值
     * @param fieldName 字段名称，用于构建异常信息
     */
    private static void requireNonNegative(long value, String fieldName) {
        if (value < MIN_RATE_BYTES_PER_SEC) {
            throw new IllegalArgumentException(fieldName + " 不能为负数: " + value);
        }
    }
}
