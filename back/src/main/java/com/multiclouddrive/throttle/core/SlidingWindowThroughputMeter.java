package com.multiclouddrive.throttle.core;

import java.util.Arrays;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.LongAdder;

/**
 * 1 秒滑动窗口吞吐速率观测器
 *
 * <p>使用 10 个 100ms 环形时间槽按单调时钟记录近 1 秒内的字节吞吐，并维护单调累计字节数、
 * 累计限流等待耗时与当前活动流计数。</p>
 */
public class SlidingWindowThroughputMeter {

    /**
     * 滑动窗口槽位数量（10 槽对应 1 秒窗口）
     */
    private static final int WINDOW_SLOT_COUNT = 10;

    /**
     * 单个时间槽持续时长（纳秒，100ms）
     */
    private static final long SLOT_DURATION_NANOS = 100_000_000L;

    /**
     * 每毫秒对应的纳秒数
     */
    private static final long NANOS_PER_MILLISECOND = 1_000_000L;

    /**
     * 槽位未初始化时的纪元占位值
     */
    private static final long INITIAL_EPOCH = -1L;

    /**
     * 起始纪元值
     */
    private static final long ZERO_EPOCH = 0L;

    /**
     * 零字节常量
     */
    private static final long ZERO_BYTES = 0L;

    /**
     * 零纳秒等待常量
     */
    private static final long ZERO_WAIT_NANOS = 0L;

    /**
     * 活动流计数下界
     */
    private static final int ZERO_ACTIVE_STREAMS = 0;

    /**
     * 单调时钟源
     */
    private final NanoClock clock;

    /**
     * 基准单调时间戳（纳秒），用于计算槽位纪元
     */
    private final long baseNanos;

    /**
     * 保护环形槽位数组读写的专用监视锁
     */
    private final Object windowLock = new Object();

    /**
     * 各时间槽累计字节数
     */
    private final long[] slotBytes = new long[WINDOW_SLOT_COUNT];

    /**
     * 各时间槽对应的纪元编号
     */
    private final long[] slotEpochs = new long[WINDOW_SLOT_COUNT];

    /**
     * 进程生命周期内单调累计吞吐字节数
     */
    private final LongAdder totalBytes = new LongAdder();

    /**
     * 进程生命周期内单调累计限流等待纳秒数
     */
    private final LongAdder totalWaitNanos = new LongAdder();

    /**
     * 当前处于打开状态的活动传输流数量
     */
    private final AtomicInteger activeStreams = new AtomicInteger(ZERO_ACTIVE_STREAMS);

    /**
     * 使用默认系统单调时钟构造 1 秒滑动窗口吞吐速率观测器
     */
    public SlidingWindowThroughputMeter() {
        this(NanoClock.systemClock());
    }

    /**
     * 使用指定单调时钟构造 1 秒滑动窗口吞吐速率观测器
     *
     * @param clock 单调时钟源，不能为空
     * @throws NullPointerException {@code clock} 为空时抛出
     */
    public SlidingWindowThroughputMeter(NanoClock clock) {
        this.clock = Objects.requireNonNull(clock, "clock 不能为空");
        this.baseNanos = this.clock.nanoTime();
        Arrays.fill(this.slotEpochs, INITIAL_EPOCH);
    }

    /**
     * 记录本次实际传输的字节数，同时更新滑动窗口槽位与累计字节总数
     *
     * @param bytes 传输字节数，小于等于 {@code 0} 时忽略
     */
    public void recordBytes(long bytes) {
        if (bytes <= ZERO_BYTES) {
            return;
        }
        this.totalBytes.add(bytes);
        synchronized (this.windowLock) {
            long epoch = currentEpoch();
            int idx = (int) (epoch % WINDOW_SLOT_COUNT);
            if (this.slotEpochs[idx] != epoch) {
                this.slotEpochs[idx] = epoch;
                this.slotBytes[idx] = bytes;
            } else {
                this.slotBytes[idx] += bytes;
            }
        }
    }

    /**
     * 计算当前 1 秒滑动窗口内的字节吞吐速率（字节/秒）
     *
     * @return 近 1 秒有效时间槽内的累计字节数
     */
    public long getCurrentBytesPerSec() {
        synchronized (this.windowLock) {
            long nowEpoch = currentEpoch();
            long sum = ZERO_BYTES;
            for (int i = 0; i < WINDOW_SLOT_COUNT; i++) {
                long epoch = this.slotEpochs[i];
                if (epoch >= ZERO_EPOCH && epoch <= nowEpoch && (nowEpoch - epoch) < WINDOW_SLOT_COUNT) {
                    sum += this.slotBytes[i];
                }
            }
            return sum;
        }
    }

    /**
     * 累加本次限流等待时长（纳秒）
     *
     * @param waitNanos 等待时长（纳秒），小于等于 {@code 0} 时忽略
     */
    public void recordWaitNanos(long waitNanos) {
        if (waitNanos > ZERO_WAIT_NANOS) {
            this.totalWaitNanos.add(waitNanos);
        }
    }

    /**
     * 获取观测器自启动以来的累计传输字节数
     *
     * @return 累计字节总数
     */
    public long getTotalBytes() {
        return this.totalBytes.sum();
    }

    /**
     * 获取观测器自启动以来的累计限流等待耗时（毫秒，向下取整）
     *
     * @return 累计等待毫秒数
     */
    public long getTotalWaitMs() {
        return this.totalWaitNanos.sum() / NANOS_PER_MILLISECOND;
    }

    /**
     * 标记一条受限流观测的传输流已打开
     */
    public void onStreamOpened() {
        this.activeStreams.incrementAndGet();
    }

    /**
     * 标记一条受限流观测的传输流已关闭；多余关闭操作将被钳制在 {@code 0}
     */
    public void onStreamClosed() {
        this.activeStreams.updateAndGet(current -> current > ZERO_ACTIVE_STREAMS ? current - 1 : ZERO_ACTIVE_STREAMS);
    }

    /**
     * 获取当前活动传输流数量
     *
     * @return 活动流数量，恒不小于 {@code 0}
     */
    public int getActiveStreams() {
        return this.activeStreams.get();
    }

    /**
     * 计算当前单调时钟相对于构造基准点所在的 100ms 槽位纪元
     *
     * @return 非负纪元编号
     */
    private long currentEpoch() {
        long elapsed = this.clock.nanoTime() - this.baseNanos;
        return elapsed <= ZERO_WAIT_NANOS ? ZERO_EPOCH : elapsed / SLOT_DURATION_NANOS;
    }
}
