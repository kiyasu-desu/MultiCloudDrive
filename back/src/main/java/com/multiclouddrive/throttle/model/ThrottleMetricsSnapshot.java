package com.multiclouddrive.throttle.model;

/**
 * 全局带宽限流实时观测指标快照
 *
 * @param uploadBytesPerSec      当前上行实时吞吐（字节/秒）
 * @param downloadBytesPerSec    当前下行实时吞吐（字节/秒）
 * @param totalUploadBytes       累计上行传输字节数
 * @param totalDownloadBytes     累计下行传输字节数
 * @param activeUploadStreams    当前活跃上行流数量
 * @param activeDownloadStreams  当前活跃下行流数量
 * @param totalThrottledWaitMs   累计因限流等待的毫秒数
 */
public record ThrottleMetricsSnapshot(
        long uploadBytesPerSec,
        long downloadBytesPerSec,
        long totalUploadBytes,
        long totalDownloadBytes,
        int activeUploadStreams,
        int activeDownloadStreams,
        long totalThrottledWaitMs
) {

    /**
     * 指标字段允许最小值
     */
    private static final long MIN_METRIC_VALUE = 0L;

    /**
     * 全零空快照实例
     */
    private static final ThrottleMetricsSnapshot EMPTY_SNAPSHOT = new ThrottleMetricsSnapshot(
            MIN_METRIC_VALUE,
            MIN_METRIC_VALUE,
            MIN_METRIC_VALUE,
            MIN_METRIC_VALUE,
            (int) MIN_METRIC_VALUE,
            (int) MIN_METRIC_VALUE,
            MIN_METRIC_VALUE
    );

    /**
     * 紧凑构造器，校验所有指标数值均非负
     */
    public ThrottleMetricsSnapshot {
        requireNonNegative(uploadBytesPerSec, "uploadBytesPerSec");
        requireNonNegative(downloadBytesPerSec, "downloadBytesPerSec");
        requireNonNegative(totalUploadBytes, "totalUploadBytes");
        requireNonNegative(totalDownloadBytes, "totalDownloadBytes");
        requireNonNegative(activeUploadStreams, "activeUploadStreams");
        requireNonNegative(activeDownloadStreams, "activeDownloadStreams");
        requireNonNegative(totalThrottledWaitMs, "totalThrottledWaitMs");
    }

    /**
     * 返回全部字段为零值的初始指标快照
     *
     * @return 全零 {@link ThrottleMetricsSnapshot} 实例
     */
    public static ThrottleMetricsSnapshot empty() {
        return EMPTY_SNAPSHOT;
    }

    /**
     * 校验指标值不小于 {@code 0}
     *
     * @param value     待校验指标值
     * @param fieldName 字段名称，用于构建异常信息
     */
    private static void requireNonNegative(long value, String fieldName) {
        if (value < MIN_METRIC_VALUE) {
            throw new IllegalArgumentException(fieldName + " 不能为负数: " + value);
        }
    }
}
