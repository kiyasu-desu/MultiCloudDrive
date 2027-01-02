package com.multiclouddrive.config;

import com.multiclouddrive.throttle.model.ThrottleMode;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * 全局带宽限流配置属性，包含默认值与跨字段一致性校验
 */
@Data
@Validated
@ConfigurationProperties(prefix = "mcd.throttle")
public class ThrottleProperties {

    /**
     * 默认限流模式
     */
    public static final ThrottleMode DEFAULT_MODE = ThrottleMode.FULL_SPEED;

    /**
     * 安静模式默认上行限速（512 KiB/s）
     */
    public static final long DEFAULT_QUIET_UPLOAD_LIMIT_BYTES_PER_SEC = 524_288L;

    /**
     * 安静模式默认下行限速（2 MiB/s）
     */
    public static final long DEFAULT_QUIET_DOWNLOAD_LIMIT_BYTES_PER_SEC = 2_097_152L;

    /**
     * 自定义与安静模式允许的默认最小限速（16 KiB/s）
     */
    public static final long DEFAULT_MIN_LIMIT_BYTES_PER_SEC = 16_384L;

    /**
     * 自定义与安静模式允许的默认最大限速（1 GiB/s）
     */
    public static final long DEFAULT_MAX_LIMIT_BYTES_PER_SEC = 1_073_741_824L;

    /**
     * 令牌桶默认切片窗口时长（毫秒）
     */
    public static final int DEFAULT_SLICE_WINDOW_MS = 100;

    /**
     * 令牌桶默认突发窗口时长（毫秒）
     */
    public static final int DEFAULT_BURST_WINDOW_MS = 250;

    /**
     * 默认最小单次读写切片字节数（4 KiB）
     */
    public static final int DEFAULT_MIN_SLICE_BYTES = 4_096;

    /**
     * 默认是否对本地存储源施加限流
     */
    public static final boolean DEFAULT_APPLY_TO_LOCAL = false;

    /**
     * 表示不限速的速率取值
     */
    private static final long UNLIMITED_BYTES_PER_SEC = 0L;

    /**
     * 速率下界与上界配置允许的最小正数限速（4 KiB/s）
     */
    private static final long MIN_CONFIGURABLE_LIMIT_BYTES_PER_SEC = 4_096L;

    /**
     * 窗口时长配置允许最小值（毫秒）
     */
    private static final int MIN_WINDOW_MS = 20;

    /**
     * 切片窗口时长配置允许最大值（毫秒）
     */
    private static final int MAX_SLICE_WINDOW_MS = 1_000;

    /**
     * 突发窗口时长配置允许最大值（毫秒）
     */
    private static final int MAX_BURST_WINDOW_MS = 5_000;

    /**
     * 最小切片字节数配置允许最小值（1 KiB）
     */
    private static final int MIN_SLICE_BYTES_LOWER_BOUND = 1_024;

    /**
     * 秒与毫秒换算系数
     */
    private static final long MILLIS_PER_SECOND = 1_000L;

    /**
     * 系统启动后的默认限流模式
     */
    @NotNull(message = "默认限流模式不能为空")
    private ThrottleMode defaultMode = DEFAULT_MODE;

    /**
     * 安静模式上行限速（字节/秒），{@code 0} 表示不限速
     */
    @NotNull(message = "安静模式上行限速不能为空")
    @Min(value = UNLIMITED_BYTES_PER_SEC, message = "安静模式上行限速不能小于 0")
    private Long quietUploadLimitBytesPerSec = DEFAULT_QUIET_UPLOAD_LIMIT_BYTES_PER_SEC;

    /**
     * 安静模式下行限速（字节/秒），{@code 0} 表示不限速
     */
    @NotNull(message = "安静模式下行限速不能为空")
    @Min(value = UNLIMITED_BYTES_PER_SEC, message = "安静模式下行限速不能小于 0")
    private Long quietDownloadLimitBytesPerSec = DEFAULT_QUIET_DOWNLOAD_LIMIT_BYTES_PER_SEC;

    /**
     * 非零限速允许的最小速率下界（字节/秒）
     */
    @NotNull(message = "最小限速下界不能为空")
    @Min(value = MIN_CONFIGURABLE_LIMIT_BYTES_PER_SEC, message = "最小限速下界不能小于 4096 字节/秒")
    private Long minLimitBytesPerSec = DEFAULT_MIN_LIMIT_BYTES_PER_SEC;

    /**
     * 非零限速允许的最大速率上界（字节/秒）
     */
    @NotNull(message = "最大限速上界不能为空")
    @Min(value = MIN_CONFIGURABLE_LIMIT_BYTES_PER_SEC, message = "最大限速上界不能小于 4096 字节/秒")
    private Long maxLimitBytesPerSec = DEFAULT_MAX_LIMIT_BYTES_PER_SEC;

    /**
     * 单次消费令牌的基准切片窗口时长（毫秒）
     */
    @NotNull(message = "切片窗口时长不能为空")
    @Min(value = MIN_WINDOW_MS, message = "切片窗口时长不能小于 20 毫秒")
    @Max(value = MAX_SLICE_WINDOW_MS, message = "切片窗口时长不能大于 1000 毫秒")
    private Integer sliceWindowMs = DEFAULT_SLICE_WINDOW_MS;

    /**
     * 令牌桶最大突发蓄水窗口时长（毫秒）
     */
    @NotNull(message = "突发窗口时长不能为空")
    @Min(value = MIN_WINDOW_MS, message = "突发窗口时长不能小于 20 毫秒")
    @Max(value = MAX_BURST_WINDOW_MS, message = "突发窗口时长不能大于 5000 毫秒")
    private Integer burstWindowMs = DEFAULT_BURST_WINDOW_MS;

    /**
     * 限流读取时的最小切片字节数
     */
    @NotNull(message = "最小切片字节数不能为空")
    @Min(value = MIN_SLICE_BYTES_LOWER_BOUND, message = "最小切片字节数不能小于 1024 字节")
    private Integer minSliceBytes = DEFAULT_MIN_SLICE_BYTES;

    /**
     * 是否对本地磁盘存储源应用全局限流策略
     */
    @NotNull(message = "本地存储限流开关不能为空")
    private Boolean applyToLocal = DEFAULT_APPLY_TO_LOCAL;

    /**
     * 校验最大限速不小于最小限速
     *
     * @return 任一关联字段为空或满足 {@code maxLimitBytesPerSec >= minLimitBytesPerSec} 时返回 {@code true}
     */
    @AssertTrue(message = "最大限速上界不能小于最小限速下界")
    public boolean isLimitRangeValid() {
        if (minLimitBytesPerSec == null || maxLimitBytesPerSec == null) {
            return true;
        }
        return maxLimitBytesPerSec >= minLimitBytesPerSec;
    }

    /**
     * 校验安静模式上下行限速分别为 {@code 0}（不限速）或位于 {@code [minLimitBytesPerSec, maxLimitBytesPerSec]} 区间内
     *
     * @return 任一关联字段为空、上下界非法或上下行限速均合法时返回 {@code true}
     */
    @AssertTrue(message = "安静模式上下行限速必须为 0 或位于 [minLimitBytesPerSec, maxLimitBytesPerSec] 区间内")
    public boolean isQuietLimitsValid() {
        if (quietUploadLimitBytesPerSec == null
                || quietDownloadLimitBytesPerSec == null
                || minLimitBytesPerSec == null
                || maxLimitBytesPerSec == null) {
            return true;
        }
        if (maxLimitBytesPerSec < minLimitBytesPerSec) {
            return true;
        }
        return isZeroOrInRange(quietUploadLimitBytesPerSec, minLimitBytesPerSec, maxLimitBytesPerSec)
                && isZeroOrInRange(quietDownloadLimitBytesPerSec, minLimitBytesPerSec, maxLimitBytesPerSec);
    }

    /**
     * 校验突发窗口不小于切片窗口
     *
     * @return 任一关联字段为空或满足 {@code burstWindowMs >= sliceWindowMs} 时返回 {@code true}
     */
    @AssertTrue(message = "突发窗口时长不能小于切片窗口时长")
    public boolean isWindowRangeValid() {
        if (sliceWindowMs == null || burstWindowMs == null) {
            return true;
        }
        return burstWindowMs >= sliceWindowMs;
    }

    /**
     * 无溢出校验最小限速对应的突发容量足以容纳最小切片字节数
     *
     * @return 任一关联字段为空、窗口或切片非法，或突发容量覆盖最小切片时返回 {@code true}
     */
    @AssertTrue(message = "最小限速与突发窗口组合的突发容量不足以容纳最小切片字节数")
    public boolean isBurstCapacitySufficientForMinSlice() {
        if (minLimitBytesPerSec == null || burstWindowMs == null || minSliceBytes == null) {
            return true;
        }
        if (burstWindowMs <= 0 || minSliceBytes <= 0) {
            return true;
        }
        long requiredMinRate = (minSliceBytes * MILLIS_PER_SECOND + burstWindowMs - 1L) / burstWindowMs;
        return minLimitBytesPerSec >= requiredMinRate;
    }

    /**
     * 判断给定速率是否为 {@code 0}（不限速）或落入闭合区间 {@code [min, max]}
     *
     * @param rate 待校验速率
     * @param min  最小允许正数速率
     * @param max  最大允许正数速率
     * @return 合法返回 {@code true}
     */
    private static boolean isZeroOrInRange(long rate, long min, long max) {
        return rate == UNLIMITED_BYTES_PER_SEC || (rate >= min && rate <= max);
    }
}
