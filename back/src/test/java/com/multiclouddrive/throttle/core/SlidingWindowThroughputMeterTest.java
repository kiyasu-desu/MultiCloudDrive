package com.multiclouddrive.throttle.core;

import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@link SlidingWindowThroughputMeter} 1 秒滑动窗口吞吐观测器确定性单元测试
 */
class SlidingWindowThroughputMeterTest {

    /**
     * 每毫秒对应的纳秒数
     */
    private static final long NANOS_PER_MILLI = 1_000_000L;

    /**
     * 验证构造器拒绝空时钟依赖
     */
    @Test
    void shouldRejectNullClock() {
        assertThatThrownBy(() -> new SlidingWindowThroughputMeter(null))
                .isInstanceOf(NullPointerException.class);
    }

    /**
     * 验证同一 1 秒窗口内跨多个 100ms 槽累加精确返回当前速率
     */
    @Test
    void shouldAccumulateBytesAcrossSlotsWithinOneSecondWindow() {
        FakeNanoClock clock = new FakeNanoClock(10_000L * NANOS_PER_MILLI);
        SlidingWindowThroughputMeter meter = new SlidingWindowThroughputMeter(clock);

        meter.recordBytes(1_000L);
        meter.recordBytes(500L);

        clock.advanceMillis(350L);
        meter.recordBytes(2_500L);

        clock.advanceMillis(550L);
        meter.recordBytes(3_000L);

        assertThat(meter.getCurrentBytesPerSec()).isEqualTo(7_000L);
        assertThat(meter.getTotalBytes()).isEqualTo(7_000L);
    }

    /**
     * 验证窗口滑动后旧槽过期归零且累计字节与等待毫秒保持单调增长
     */
    @Test
    void shouldExpireOldSlotsWhileKeepingMonotonicTotals() {
        FakeNanoClock clock = new FakeNanoClock(0L);
        SlidingWindowThroughputMeter meter = new SlidingWindowThroughputMeter(clock);

        meter.recordBytes(1_000L);
        meter.recordWaitNanos(12_500_000L);

        clock.advanceMillis(350L);
        meter.recordBytes(2_000L);
        meter.recordWaitNanos(7_500_000L);

        clock.advanceMillis(550L);
        meter.recordBytes(3_000L);

        // 推进至 1000ms：0ms 槽（epoch 0）已滑出 10 槽窗口，仅保留 350ms 与 900ms 槽
        clock.advanceMillis(100L);
        assertThat(meter.getCurrentBytesPerSec()).isEqualTo(5_000L);
        assertThat(meter.getTotalBytes()).isEqualTo(6_000L);
        assertThat(meter.getTotalWaitMs()).isEqualTo(20L);

        // 推进至 2000ms：全部槽均已过期，瞬时速率归零但累计值保持不变
        clock.advanceMillis(1_000L);
        assertThat(meter.getCurrentBytesPerSec()).isZero();
        assertThat(meter.getTotalBytes()).isEqualTo(6_000L);
        assertThat(meter.getTotalWaitMs()).isEqualTo(20L);

        // 复用旧槽索引时应覆写而非叠加过期数据
        meter.recordBytes(400L);
        assertThat(meter.getCurrentBytesPerSec()).isEqualTo(400L);
        assertThat(meter.getTotalBytes()).isEqualTo(6_400L);
    }

    /**
     * 验证非正字节/等待记录被安全忽略，以及活动流计数不会出现负值
     */
    @Test
    void shouldIgnoreNonPositiveValuesAndClampActiveStreamsAtZero() {
        FakeNanoClock clock = new FakeNanoClock(0L);
        SlidingWindowThroughputMeter meter = new SlidingWindowThroughputMeter(clock);

        meter.recordBytes(0L);
        meter.recordBytes(-512L);
        meter.recordWaitNanos(0L);
        meter.recordWaitNanos(-1_000_000L);

        assertThat(meter.getCurrentBytesPerSec()).isZero();
        assertThat(meter.getTotalBytes()).isZero();
        assertThat(meter.getTotalWaitMs()).isZero();

        meter.onStreamClosed();
        assertThat(meter.getActiveStreams()).isZero();

        meter.onStreamOpened();
        meter.onStreamOpened();
        assertThat(meter.getActiveStreams()).isEqualTo(2);

        meter.onStreamClosed();
        assertThat(meter.getActiveStreams()).isEqualTo(1);

        meter.onStreamClosed();
        meter.onStreamClosed();
        assertThat(meter.getActiveStreams()).isZero();
    }

    /**
     * 测试用可手动推进的假单调时钟
     */
    private static final class FakeNanoClock implements NanoClock {

        /**
         * 当前假时间戳（纳秒）
         */
        private final AtomicLong currentNanos;

        /**
         * 构造假单调时钟
         *
         * @param initialNanos 初始时间戳（纳秒）
         */
        private FakeNanoClock(long initialNanos) {
            this.currentNanos = new AtomicLong(initialNanos);
        }

        @Override
        public long nanoTime() {
            return this.currentNanos.get();
        }

        /**
         * 按毫秒推进假时钟
         *
         * @param millis 推进毫秒数
         */
        private void advanceMillis(long millis) {
            this.currentNanos.addAndGet(millis * NANOS_PER_MILLI);
        }
    }
}
