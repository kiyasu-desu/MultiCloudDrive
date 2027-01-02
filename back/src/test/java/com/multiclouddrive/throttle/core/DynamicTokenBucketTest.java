package com.multiclouddrive.throttle.core;

import com.multiclouddrive.throttle.core.DynamicTokenBucket.AcquireResult;
import org.junit.jupiter.api.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@link DynamicTokenBucket} 确定性时钟与多线程唤醒单元测试
 */
class DynamicTokenBucketTest {

    /**
     * 默认切片窗口（毫秒）
     */
    private static final int DEFAULT_SLICE_WINDOW_MS = 100;

    /**
     * 默认突发窗口（毫秒）
     */
    private static final int DEFAULT_BURST_WINDOW_MS = 250;

    /**
     * 默认最小切片字节数
     */
    private static final int DEFAULT_MIN_SLICE_BYTES = 4_096;

    /**
     * 512 KiB/s 速率（字节/秒）
     */
    private static final long RATE_512_KIB = 524_288L;

    /**
     * 2 MiB/s 速率（字节/秒）
     */
    private static final long RATE_2_MIB = 2_097_152L;

    /**
     * 16 KiB/s 速率（字节/秒）
     */
    private static final long RATE_16_KIB = 16_384L;

    /**
     * 512 KiB/s 在 100ms 切片窗口下的理论切片大小（字节）
     */
    private static final int EXPECTED_512_KIB_SLICE = 52_428;

    /**
     * 512 KiB/s 在 250ms 突发窗口下的理论突发上限（字节）
     */
    private static final int EXPECTED_512_KIB_BURST = 131_072;

    /**
     * 1 秒对应的纳秒数
     */
    private static final long NANOS_PER_SECOND = 1_000_000_000L;

    /**
     * 1 毫秒对应的纳秒数
     */
    private static final long NANOS_PER_MILLI = 1_000_000L;

    /**
     * 误差容忍比例（2%）
     */
    private static final double WAIT_ERROR_TOLERANCE = 0.02;

    /**
     * 多线程测试等待进入阻塞态的最大轮询时间（毫秒）
     */
    private static final long PARK_WAIT_TIMEOUT_MS = 2_000L;

    /**
     * 多线程唤醒最大允许耗时（毫秒）
     */
    private static final long MAX_WAKEUP_ELAPSED_MS = 500L;

    /**
     * 线程 join 超时时间（毫秒）
     */
    private static final long THREAD_JOIN_TIMEOUT_MS = 2_000L;

    /**
     * 轮询线程状态时的短退避间隔（纳秒）
     */
    private static final long POLL_PARK_NANOS = 1_000_000L;

    @Test
    void shouldFastPathWhenUnlimitedOrBypassedOrNonPositiveRequest() throws Exception {
        AtomicBoolean clockCalled = new AtomicBoolean(false);
        NanoClock spyClock = () -> {
            clockCalled.set(true);
            return 0L;
        };

        DynamicTokenBucket unlimitedBucket = new DynamicTokenBucket(
                0L, DEFAULT_SLICE_WINDOW_MS, DEFAULT_BURST_WINDOW_MS, DEFAULT_MIN_SLICE_BYTES, spyClock
        );
        // 构造时允许读取初始时间戳，此后无锁快路径不应依赖时钟推进
        clockCalled.set(false);

        AcquireResult unlimitedResult = unlimitedBucket.acquire(65_536, () -> false);
        assertThat(unlimitedResult).isEqualTo(AcquireResult.unthrottled(65_536, 0L));
        assertThat(unlimitedResult.throttled()).isFalse();
        assertThat(unlimitedResult.grantedBytes()).isEqualTo(65_536);
        assertThat(unlimitedResult.waitNanos()).isZero();
        assertThat(clockCalled).isFalse();
        assertThat(unlimitedBucket.getRateBytesPerSec()).isZero();

        DynamicTokenBucket limitedBucket = new DynamicTokenBucket(
                RATE_512_KIB, DEFAULT_SLICE_WINDOW_MS, DEFAULT_BURST_WINDOW_MS, DEFAULT_MIN_SLICE_BYTES, spyClock
        );
        clockCalled.set(false);

        AcquireResult bypassedResult = limitedBucket.acquire(32_768, () -> true);
        assertThat(bypassedResult).isEqualTo(AcquireResult.unthrottled(32_768, 0L));
        assertThat(clockCalled).isFalse();

        AcquireResult zeroResult = limitedBucket.acquire(0, null);
        assertThat(zeroResult).isEqualTo(AcquireResult.unthrottled(0, 0L));

        AcquireResult negativeResult = limitedBucket.acquire(-1024, null);
        assertThat(negativeResult).isEqualTo(AcquireResult.unthrottled(0, 0L));
    }

    @Test
    void shouldValidateConstructorAndMethodArgumentsAndAcquireResult() {
        NanoClock clock = () -> 0L;

        assertThatThrownBy(() -> new DynamicTokenBucket(
                -1L, DEFAULT_SLICE_WINDOW_MS, DEFAULT_BURST_WINDOW_MS, DEFAULT_MIN_SLICE_BYTES, clock
        )).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new DynamicTokenBucket(
                RATE_512_KIB, 0, DEFAULT_BURST_WINDOW_MS, DEFAULT_MIN_SLICE_BYTES, clock
        )).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new DynamicTokenBucket(
                RATE_512_KIB, DEFAULT_SLICE_WINDOW_MS, DEFAULT_SLICE_WINDOW_MS - 1, DEFAULT_MIN_SLICE_BYTES, clock
        )).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new DynamicTokenBucket(
                RATE_512_KIB, DEFAULT_SLICE_WINDOW_MS, DEFAULT_BURST_WINDOW_MS, 0, clock
        )).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new DynamicTokenBucket(
                RATE_512_KIB, DEFAULT_SLICE_WINDOW_MS, DEFAULT_BURST_WINDOW_MS, DEFAULT_MIN_SLICE_BYTES, null
        )).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new DynamicTokenBucket(
                RATE_512_KIB, DEFAULT_SLICE_WINDOW_MS, DEFAULT_BURST_WINDOW_MS, DEFAULT_MIN_SLICE_BYTES, clock, null
        )).isInstanceOf(NullPointerException.class);

        DynamicTokenBucket bucket = new DynamicTokenBucket(
                RATE_512_KIB, DEFAULT_SLICE_WINDOW_MS, DEFAULT_BURST_WINDOW_MS, DEFAULT_MIN_SLICE_BYTES, clock
        );
        assertThatThrownBy(() -> bucket.setRate(-100L)).isInstanceOf(IllegalArgumentException.class);

        assertThatThrownBy(() -> new AcquireResult(-1, false, 0L)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AcquireResult(1, true, -1L)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void shouldStartWithOneSliceAfterEnablingAndMatchTheoreticalWaitAndClampBurst() throws Exception {
        FakeNanoClock clock = new FakeNanoClock(1_000_000L);
        DynamicTokenBucket bucket = new DynamicTokenBucket(
                0L, DEFAULT_SLICE_WINDOW_MS, DEFAULT_BURST_WINDOW_MS, DEFAULT_MIN_SLICE_BYTES, clock,
                (condition, waitNanos) -> {
                    clock.advanceNanos(waitNanos);
                    return 0L;
                }
        );

        bucket.setRate(RATE_512_KIB);
        assertThat(bucket.getRateBytesPerSec()).isEqualTo(RATE_512_KIB);

        int remaining = (int) RATE_512_KIB;
        long totalWaitNanos = 0L;
        int firstGranted = -1;
        while (remaining > 0) {
            AcquireResult result = bucket.acquire(remaining, null);
            assertThat(result.throttled()).isTrue();
            assertThat(result.grantedBytes()).isGreaterThan(0);
            if (firstGranted < 0) {
                firstGranted = result.grantedBytes();
                assertThat(result.waitNanos()).isZero();
            }
            totalWaitNanos += result.waitNanos();
            remaining -= result.grantedBytes();
        }

        assertThat(firstGranted).isEqualTo(EXPECTED_512_KIB_SLICE);

        double expectedWaitNanos = ((RATE_512_KIB - EXPECTED_512_KIB_SLICE) * (double) NANOS_PER_SECOND)
                / RATE_512_KIB;
        double relativeError = Math.abs(totalWaitNanos - expectedWaitNanos) / expectedWaitNanos;
        assertThat(relativeError).isLessThan(WAIT_ERROR_TOLERANCE);

        // 空桶闲置 10 秒，补桶结果仍须钳制在 250ms 突发上限（131_072 B）
        clock.advanceNanos(10L * NANOS_PER_SECOND);
        assertExactAvailableBurst(bucket, EXPECTED_512_KIB_BURST);
    }

    @Test
    void shouldRefundUnusedBytesClampedToBurstAndIgnoreNonPositive() throws Exception {
        FakeNanoClock clock = new FakeNanoClock(0L);
        DynamicTokenBucket bucket = new DynamicTokenBucket(
                RATE_512_KIB, DEFAULT_SLICE_WINDOW_MS, DEFAULT_BURST_WINDOW_MS, DEFAULT_MIN_SLICE_BYTES, clock,
                (condition, waitNanos) -> {
                    clock.advanceNanos(waitNanos);
                    return 0L;
                }
        );

        // 消耗掉初始 100ms 切片，使桶归零
        AcquireResult first = bucket.acquire(EXPECTED_512_KIB_SLICE, null);
        assertThat(first.grantedBytes()).isEqualTo(EXPECTED_512_KIB_SLICE);
        assertThat(first.waitNanos()).isZero();

        // 无效退还不应产生任何可用令牌
        bucket.refund(0);
        bucket.refund(-4_096);

        // 退还超出突发上限的字节数，最终可用字节须钳制在突发上限
        bucket.refund(EXPECTED_512_KIB_BURST * 2);
        assertExactAvailableBurst(bucket, EXPECTED_512_KIB_BURST);
    }

    @Test
    void shouldClampTokensAndShrinkPermitWithoutDeadlockWhenRateDropsSharply() throws Exception {
        FakeNanoClock clock = new FakeNanoClock(0L);
        DynamicTokenBucket bucket = new DynamicTokenBucket(
                RATE_2_MIB, DEFAULT_SLICE_WINDOW_MS, DEFAULT_BURST_WINDOW_MS, DEFAULT_MIN_SLICE_BYTES, clock,
                (condition, waitNanos) -> {
                    clock.advanceNanos(waitNanos);
                    return 0L;
                }
        );

        // 推进 1 秒确保 2 MiB/s 突发桶已满
        clock.advanceNanos(NANOS_PER_SECOND);

        // 骤降至 16 KiB/s：突发上限与目标切片均应收缩至 4096 B
        bucket.setRate(RATE_16_KIB);

        AcquireResult firstAfterDrop = bucket.acquire(65_536, null);
        assertThat(firstAfterDrop.throttled()).isTrue();
        assertThat(firstAfterDrop.grantedBytes()).isEqualTo(DEFAULT_MIN_SLICE_BYTES);
        assertThat(firstAfterDrop.waitNanos()).isZero();

        // 存量令牌必须已被钳制至 4096 B，下一次申请需按 16 KiB/s 补足 4096 B（0.25s）
        AcquireResult secondAfterDrop = bucket.acquire(65_536, null);
        assertThat(secondAfterDrop.throttled()).isTrue();
        assertThat(secondAfterDrop.grantedBytes()).isEqualTo(DEFAULT_MIN_SLICE_BYTES);
        assertThat(secondAfterDrop.waitNanos()).isEqualTo(250L * NANOS_PER_MILLI);
    }

    @Test
    void shouldWakeBlockedThreadImmediatelyWhenRateIsCleared() throws Exception {
        DynamicTokenBucket bucket = new DynamicTokenBucket(
                RATE_16_KIB, DEFAULT_SLICE_WINDOW_MS, DEFAULT_BURST_WINDOW_MS, DEFAULT_MIN_SLICE_BYTES,
                NanoClock.systemClock()
        );
        // 先耗尽初始切片
        assertThat(bucket.acquire(DEFAULT_MIN_SLICE_BYTES, null).grantedBytes()).isEqualTo(DEFAULT_MIN_SLICE_BYTES);

        CountDownLatch entered = new CountDownLatch(1);
        AtomicReference<AcquireResult> resultRef = new AtomicReference<>();
        AtomicReference<Throwable> errorRef = new AtomicReference<>();

        Thread waiter = new Thread(() -> {
            entered.countDown();
            try {
                resultRef.set(bucket.acquire(65_536, () -> false));
            } catch (Throwable ex) {
                errorRef.set(ex);
            }
        }, "throttle-rate-clear-waiter");

        long startNanos = 0L;
        waiter.start();
        try {
            assertThat(entered.await(PARK_WAIT_TIMEOUT_MS, TimeUnit.MILLISECONDS)).isTrue();
            assertThat(waitUntilWaiting(waiter, PARK_WAIT_TIMEOUT_MS)).isTrue();

            startNanos = System.nanoTime();
            bucket.setRate(0L);
            waiter.join(THREAD_JOIN_TIMEOUT_MS);
            long elapsedMs = (System.nanoTime() - startNanos) / NANOS_PER_MILLI;

            assertThat(waiter.isAlive()).isFalse();
            assertThat(errorRef.get()).isNull();
            assertThat(elapsedMs).isLessThan(MAX_WAKEUP_ELAPSED_MS);
            assertThat(resultRef.get()).isNotNull();
            assertThat(resultRef.get().throttled()).isFalse();
            assertThat(resultRef.get().grantedBytes()).isEqualTo(65_536);
        } finally {
            cleanupThread(waiter);
        }
    }

    @Test
    void shouldWakeBlockedThreadImmediatelyWhenPolicyChangesToBypass() throws Exception {
        DynamicTokenBucket bucket = new DynamicTokenBucket(
                RATE_16_KIB, DEFAULT_SLICE_WINDOW_MS, DEFAULT_BURST_WINDOW_MS, DEFAULT_MIN_SLICE_BYTES,
                NanoClock.systemClock()
        );
        assertThat(bucket.acquire(DEFAULT_MIN_SLICE_BYTES, null).grantedBytes()).isEqualTo(DEFAULT_MIN_SLICE_BYTES);

        AtomicBoolean bypass = new AtomicBoolean(false);
        CountDownLatch entered = new CountDownLatch(1);
        AtomicReference<AcquireResult> resultRef = new AtomicReference<>();
        AtomicReference<Throwable> errorRef = new AtomicReference<>();

        Thread waiter = new Thread(() -> {
            entered.countDown();
            try {
                resultRef.set(bucket.acquire(32_768, bypass::get));
            } catch (Throwable ex) {
                errorRef.set(ex);
            }
        }, "throttle-bypass-waiter");

        waiter.start();
        try {
            assertThat(entered.await(PARK_WAIT_TIMEOUT_MS, TimeUnit.MILLISECONDS)).isTrue();
            assertThat(waitUntilWaiting(waiter, PARK_WAIT_TIMEOUT_MS)).isTrue();

            long startNanos = System.nanoTime();
            bypass.set(true);
            bucket.signalPolicyChanged();
            waiter.join(THREAD_JOIN_TIMEOUT_MS);
            long elapsedMs = (System.nanoTime() - startNanos) / NANOS_PER_MILLI;

            assertThat(waiter.isAlive()).isFalse();
            assertThat(errorRef.get()).isNull();
            assertThat(elapsedMs).isLessThan(MAX_WAKEUP_ELAPSED_MS);
            assertThat(resultRef.get()).isNotNull();
            assertThat(resultRef.get().throttled()).isFalse();
            assertThat(resultRef.get().grantedBytes()).isEqualTo(32_768);
        } finally {
            cleanupThread(waiter);
        }
    }

    @Test
    void shouldPropagateInterruptWhenBlockedThreadIsInterrupted() throws Exception {
        DynamicTokenBucket bucket = new DynamicTokenBucket(
                RATE_16_KIB, DEFAULT_SLICE_WINDOW_MS, DEFAULT_BURST_WINDOW_MS, DEFAULT_MIN_SLICE_BYTES,
                NanoClock.systemClock()
        );
        assertThat(bucket.acquire(DEFAULT_MIN_SLICE_BYTES, null).grantedBytes()).isEqualTo(DEFAULT_MIN_SLICE_BYTES);

        CountDownLatch entered = new CountDownLatch(1);
        AtomicReference<Throwable> errorRef = new AtomicReference<>();

        Thread waiter = new Thread(() -> {
            entered.countDown();
            try {
                bucket.acquire(DEFAULT_MIN_SLICE_BYTES, () -> false);
            } catch (Throwable ex) {
                errorRef.set(ex);
            }
        }, "throttle-interrupt-waiter");

        waiter.start();
        try {
            assertThat(entered.await(PARK_WAIT_TIMEOUT_MS, TimeUnit.MILLISECONDS)).isTrue();
            assertThat(waitUntilWaiting(waiter, PARK_WAIT_TIMEOUT_MS)).isTrue();

            long startNanos = System.nanoTime();
            waiter.interrupt();
            waiter.join(THREAD_JOIN_TIMEOUT_MS);
            long elapsedMs = (System.nanoTime() - startNanos) / NANOS_PER_MILLI;

            assertThat(waiter.isAlive()).isFalse();
            assertThat(elapsedMs).isLessThan(MAX_WAKEUP_ELAPSED_MS);
            assertThat(errorRef.get()).isInstanceOf(InterruptedException.class);
        } finally {
            cleanupThread(waiter);
        }
    }

    /**
     * 断言桶内当前可无等待发放的字节数精确等于预期突发上限，且再申请 1 字节必然触发等待
     *
     * @param bucket        待测令牌桶
     * @param expectedBurst 预期突发上限字节数
     * @throws InterruptedException 线程被中断时抛出
     */
    private static void assertExactAvailableBurst(DynamicTokenBucket bucket, int expectedBurst)
            throws InterruptedException {
        int remaining = expectedBurst;
        while (remaining > 0) {
            AcquireResult result = bucket.acquire(remaining, null);
            assertThat(result.throttled()).isTrue();
            assertThat(result.waitNanos()).isZero();
            remaining -= result.grantedBytes();
        }
        AcquireResult overflow = bucket.acquire(1, null);
        assertThat(overflow.throttled()).isTrue();
        assertThat(overflow.grantedBytes()).isEqualTo(1);
        assertThat(overflow.waitNanos()).isPositive();
    }

    /**
     * 轮询等待目标线程进入等待状态（{@code WAITING} 或 {@code TIMED_WAITING}）
     *
     * @param thread    待观察线程
     * @param timeoutMs 最大等待毫秒数
     * @return 是否在超时前进入等待态
     */
    private static boolean waitUntilWaiting(Thread thread, long timeoutMs) {
        long deadlineNanos = System.nanoTime() + timeoutMs * NANOS_PER_MILLI;
        while (System.nanoTime() < deadlineNanos) {
            Thread.State state = thread.getState();
            if (state == Thread.State.WAITING || state == Thread.State.TIMED_WAITING) {
                return true;
            }
            if (state == Thread.State.TERMINATED) {
                return false;
            }
            LockSupport.parkNanos(POLL_PARK_NANOS);
        }
        return false;
    }

    /**
     * 在测试收尾阶段确保辅助线程已退出，避免线程泄漏
     *
     * @param thread 待清理线程
     * @throws InterruptedException 等待线程退出时被中断
     */
    private static void cleanupThread(Thread thread) throws InterruptedException {
        if (thread.isAlive()) {
            thread.interrupt();
            thread.join(THREAD_JOIN_TIMEOUT_MS);
        }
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
         * 推进假时钟
         *
         * @param deltaNanos 推进的纳秒数
         */
        private void advanceNanos(long deltaNanos) {
            this.currentNanos.addAndGet(deltaNanos);
        }
    }
}
