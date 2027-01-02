package com.multiclouddrive.throttle.core;

import java.util.Objects;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BooleanSupplier;

/**
 * 可唤醒懒补动态令牌桶
 *
 * <p>采用公平锁、条件变量与无锁快路径实现双向带宽限流，不创建任何后台补桶线程；
 * 支持按切片窗口预扣令牌、短读退还以及策略/速率变更时的即时唤醒。</p>
 */
public class DynamicTokenBucket {

    /**
     * 表示不限速的速率值（字节/秒）
     */
    private static final long UNLIMITED_RATE = 0L;

    /**
     * 零字节常量
     */
    private static final int ZERO_BYTES = 0;

    /**
     * 零纳秒常量
     */
    private static final long ZERO_NANOS = 0L;

    /**
     * 最小单次等待纳秒数，避免零值空转
     */
    private static final long MIN_WAIT_NANOS = 1L;

    /**
     * 零令牌浮点常量
     */
    private static final double ZERO_TOKENS = 0.0;

    /**
     * 浮点令牌比较容差，防止浮点尾差导致虚假等待
     */
    private static final double TOKEN_EPSILON = 1e-9;

    /**
     * 每秒纳秒数
     */
    private static final double NANOS_PER_SECOND = 1_000_000_000.0;

    /**
     * 每秒毫秒数
     */
    private static final double MILLIS_PER_SECOND = 1_000.0;

    /**
     * 默认不绕过限流的断言实现
     */
    private static final BooleanSupplier NO_BYPASS = () -> false;

    /**
     * 默认条件等待策略，委托 {@link Condition#awaitNanos(long)}
     */
    private static final AwaitStrategy DEFAULT_AWAIT_STRATEGY = Condition::awaitNanos;

    /**
     * 保护令牌状态与速率重算的公平互斥锁
     */
    private final ReentrantLock lock = new ReentrantLock(true);

    /**
     * 令牌可用或策略/速率变更时的唤醒条件
     */
    private final Condition tokensAvailable = this.lock.newCondition();

    /**
     * 切片窗口时长（毫秒）
     */
    private final int sliceWindowMs;

    /**
     * 突发窗口时长（毫秒）
     */
    private final int burstWindowMs;

    /**
     * 最小切片字节数
     */
    private final int minSliceBytes;

    /**
     * 单调时钟源
     */
    private final NanoClock clock;

    /**
     * 条件等待策略，用于生产阻塞或测试确定性推进
     */
    private final AwaitStrategy awaitStrategy;

    /**
     * 当前生效速率（字节/秒），{@code 0} 表示不限速
     */
    private volatile long rateBytesPerSec;

    /**
     * 当前突发容量上限（字节）
     */
    private double burstCapacityBytes;

    /**
     * 当前单次目标切片大小（字节），满足 {@code 1 <= targetSliceBytes <= burstCapacityBytes}（限速时）
     */
    private int targetSliceBytes;

    /**
     * 当前桶内可用令牌数（字节）
     */
    private double availableTokens;

    /**
     * 上次补桶的单调时间戳（纳秒）
     */
    private long lastRefillNanos;

    /**
     * 使用默认 {@link Condition#awaitNanos(long)} 等待策略构造动态令牌桶
     *
     * @param initialRateBytesPerSec 初始速率（字节/秒），{@code 0} 表示不限速
     * @param sliceWindowMs          切片窗口时长（毫秒），必须大于 {@code 0}
     * @param burstWindowMs          突发窗口时长（毫秒），必须不小于 {@code sliceWindowMs}
     * @param minSliceBytes          最小切片字节数，必须大于 {@code 0}
     * @param clock                  单调时钟源，不能为空
     * @throws IllegalArgumentException 参数范围非法时抛出
     * @throws NullPointerException     {@code clock} 为空时抛出
     */
    public DynamicTokenBucket(
            long initialRateBytesPerSec,
            int sliceWindowMs,
            int burstWindowMs,
            int minSliceBytes,
            NanoClock clock
    ) {
        this(initialRateBytesPerSec, sliceWindowMs, burstWindowMs, minSliceBytes, clock, DEFAULT_AWAIT_STRATEGY);
    }

    /**
     * 使用自定义等待策略构造动态令牌桶（包私有，供确定性单元测试注入）
     *
     * @param initialRateBytesPerSec 初始速率（字节/秒），{@code 0} 表示不限速
     * @param sliceWindowMs          切片窗口时长（毫秒），必须大于 {@code 0}
     * @param burstWindowMs          突发窗口时长（毫秒），必须不小于 {@code sliceWindowMs}
     * @param minSliceBytes          最小切片字节数，必须大于 {@code 0}
     * @param clock                  单调时钟源，不能为空
     * @param awaitStrategy          条件等待策略，不能为空
     * @throws IllegalArgumentException 参数范围非法时抛出
     * @throws NullPointerException     {@code clock} 或 {@code awaitStrategy} 为空时抛出
     */
    DynamicTokenBucket(
            long initialRateBytesPerSec,
            int sliceWindowMs,
            int burstWindowMs,
            int minSliceBytes,
            NanoClock clock,
            AwaitStrategy awaitStrategy
    ) {
        requireNonNegativeRate(initialRateBytesPerSec, "initialRateBytesPerSec");
        if (sliceWindowMs <= ZERO_BYTES) {
            throw new IllegalArgumentException("sliceWindowMs 必须大于 0: " + sliceWindowMs);
        }
        if (burstWindowMs < sliceWindowMs) {
            throw new IllegalArgumentException(
                    "burstWindowMs 不能小于 sliceWindowMs: burst=" + burstWindowMs + ", slice=" + sliceWindowMs
            );
        }
        if (minSliceBytes <= ZERO_BYTES) {
            throw new IllegalArgumentException("minSliceBytes 必须大于 0: " + minSliceBytes);
        }
        this.clock = Objects.requireNonNull(clock, "clock 不能为空");
        this.awaitStrategy = Objects.requireNonNull(awaitStrategy, "awaitStrategy 不能为空");
        this.sliceWindowMs = sliceWindowMs;
        this.burstWindowMs = burstWindowMs;
        this.minSliceBytes = minSliceBytes;
        this.rateBytesPerSec = initialRateBytesPerSec;
        updateLimitsLocked(initialRateBytesPerSec);
        if (initialRateBytesPerSec > UNLIMITED_RATE) {
            this.availableTokens = this.targetSliceBytes;
        } else {
            this.availableTokens = ZERO_TOKENS;
        }
        this.lastRefillNanos = this.clock.nanoTime();
    }

    /**
     * 申请指定字节数的发送或接收配额；若当前不限速或命中绕过条件则立即无锁放行
     *
     * @param requestedBytes 请求的字节数，小于等于 {@code 0} 时返回 {@code unthrottled(0, 0)}
     * @param bypassSupplier 绕过限流判断断言，为空时视为恒不绕过
     * @return 许可结果，包含实授字节数、是否经过限流与累计等待纳秒数
     * @throws InterruptedException 阻塞等待令牌期间线程被中断时抛出
     */
    public AcquireResult acquire(int requestedBytes, BooleanSupplier bypassSupplier) throws InterruptedException {
        if (requestedBytes <= ZERO_BYTES) {
            return AcquireResult.unthrottled(ZERO_BYTES, ZERO_NANOS);
        }
        BooleanSupplier effectiveBypass = bypassSupplier != null ? bypassSupplier : NO_BYPASS;
        if (this.rateBytesPerSec == UNLIMITED_RATE || effectiveBypass.getAsBoolean()) {
            return AcquireResult.unthrottled(requestedBytes, ZERO_NANOS);
        }

        long totalWaitNanos = ZERO_NANOS;
        this.lock.lockInterruptibly();
        try {
            while (true) {
                long currentRate = this.rateBytesPerSec;
                if (currentRate == UNLIMITED_RATE || effectiveBypass.getAsBoolean()) {
                    return AcquireResult.unthrottled(requestedBytes, totalWaitNanos);
                }

                refillLocked(this.clock.nanoTime());
                int permit = Math.min(requestedBytes, this.targetSliceBytes);
                if (this.availableTokens + TOKEN_EPSILON >= permit) {
                    this.availableTokens = Math.max(ZERO_TOKENS, this.availableTokens - permit);
                    return AcquireResult.throttled(permit, totalWaitNanos);
                }

                long waitNanos = Math.max(
                        MIN_WAIT_NANOS,
                        (long) Math.ceil(((permit - this.availableTokens) * NANOS_PER_SECOND) / currentRate)
                );
                long beforeWait = this.clock.nanoTime();
                this.awaitStrategy.awaitNanos(this.tokensAvailable, waitNanos);
                long delta = this.clock.nanoTime() - beforeWait;
                if (delta > ZERO_NANOS) {
                    totalWaitNanos += delta;
                }
            }
        } finally {
            this.lock.unlock();
        }
    }

    /**
     * 退还短读或提前结束而未实际消耗的字节令牌，退还后仍受突发容量上限钳制
     *
     * @param unusedBytes 未消耗的字节数，小于等于 {@code 0} 时忽略
     */
    public void refund(int unusedBytes) {
        if (unusedBytes <= ZERO_BYTES) {
            return;
        }
        this.lock.lock();
        try {
            if (this.rateBytesPerSec > UNLIMITED_RATE) {
                refillLocked(this.clock.nanoTime());
                this.availableTokens = Math.min(this.burstCapacityBytes, this.availableTokens + unusedBytes);
                this.tokensAvailable.signalAll();
            }
        } finally {
            this.lock.unlock();
        }
    }

    /**
     * 动态更新限流速率并即时唤醒全部等待线程
     *
     * @param newRateBytesPerSec 新速率（字节/秒），{@code 0} 表示不限速
     * @throws IllegalArgumentException 新速率为负数时抛出
     */
    public void setRate(long newRateBytesPerSec) {
        requireNonNegativeRate(newRateBytesPerSec, "newRateBytesPerSec");
        this.lock.lock();
        try {
            long now = this.clock.nanoTime();
            long oldRate = this.rateBytesPerSec;
            if (oldRate > UNLIMITED_RATE) {
                refillLocked(now);
            }
            this.rateBytesPerSec = newRateBytesPerSec;
            updateLimitsLocked(newRateBytesPerSec);
            if (newRateBytesPerSec == UNLIMITED_RATE) {
                this.availableTokens = ZERO_TOKENS;
                this.lastRefillNanos = now;
            } else if (oldRate == UNLIMITED_RATE) {
                this.availableTokens = this.targetSliceBytes;
                this.lastRefillNanos = now;
            } else {
                this.availableTokens = Math.min(this.availableTokens, this.burstCapacityBytes);
            }
            this.tokensAvailable.signalAll();
        } finally {
            this.lock.unlock();
        }
    }

    /**
     * 通知策略绕过条件等外部状态已变更，即时唤醒全部等待线程重新检查
     */
    public void signalPolicyChanged() {
        this.lock.lock();
        try {
            this.tokensAvailable.signalAll();
        } finally {
            this.lock.unlock();
        }
    }

    /**
     * 获取当前生效的速率上限（字节/秒）
     *
     * @return 当前速率上限，{@code 0} 表示不限速
     */
    public long getRateBytesPerSec() {
        return this.rateBytesPerSec;
    }

    /**
     * 在持有锁的前提下按单调时间差懒补令牌
     *
     * @param now 当前单调时钟读数（纳秒）
     */
    private void refillLocked(long now) {
        long elapsedNanos = now - this.lastRefillNanos;
        if (elapsedNanos > ZERO_NANOS) {
            double addedTokens = (elapsedNanos * (double) this.rateBytesPerSec) / NANOS_PER_SECOND;
            this.availableTokens = Math.min(this.burstCapacityBytes, this.availableTokens + addedTokens);
            this.lastRefillNanos = now;
        }
    }

    /**
     * 在持有锁的前提下按速率重算突发上限与目标切片字节数
     *
     * @param rate 目标速率（字节/秒）
     */
    private void updateLimitsLocked(long rate) {
        if (rate == UNLIMITED_RATE) {
            this.burstCapacityBytes = ZERO_TOKENS;
            this.targetSliceBytes = ZERO_BYTES;
            return;
        }
        double burst = Math.max(
                this.minSliceBytes,
                Math.floor((rate * (double) this.burstWindowMs) / MILLIS_PER_SECOND)
        );
        long rawSlice = Math.max(
                this.minSliceBytes,
                (long) Math.floor((rate * (double) this.sliceWindowMs) / MILLIS_PER_SECOND)
        );
        long burstFloor = (long) Math.floor(burst);
        this.burstCapacityBytes = burst;
        this.targetSliceBytes = (int) Math.min(Integer.MAX_VALUE, Math.min(burstFloor, rawSlice));
    }

    /**
     * 校验速率值非负
     *
     * @param rate      待校验速率值
     * @param fieldName 字段名称
     * @throws IllegalArgumentException 速率小于 {@code 0} 时抛出
     */
    private static void requireNonNegativeRate(long rate, String fieldName) {
        if (rate < UNLIMITED_RATE) {
            throw new IllegalArgumentException(fieldName + " 不能为负数: " + rate);
        }
    }

    /**
     * 令牌申请结果，为 I/O 热路径内部结果对象，不参与 JSON 序列化
     *
     * @param grantedBytes 本次实授字节数，必须不小于 {@code 0}
     * @param throttled    是否实际经过限流令牌桶判定
     * @param waitNanos    本次申请累计阻塞等待时长（纳秒），必须不小于 {@code 0}
     */
    public record AcquireResult(int grantedBytes, boolean throttled, long waitNanos) {

        /**
         * 紧凑构造器，校验字节数与等待时长均非负
         *
         * @throws IllegalArgumentException {@code grantedBytes} 或 {@code waitNanos} 为负数时抛出
         */
        public AcquireResult {
            if (grantedBytes < ZERO_BYTES) {
                throw new IllegalArgumentException("grantedBytes 不能为负数: " + grantedBytes);
            }
            if (waitNanos < ZERO_NANOS) {
                throw new IllegalArgumentException("waitNanos 不能为负数: " + waitNanos);
            }
        }

        /**
         * 构建未经过限流判定（直接放行）的结果
         *
         * @param grantedBytes 实授字节数
         * @param waitNanos    累计等待时长（纳秒）
         * @return 非限流放行结果
         */
        public static AcquireResult unthrottled(int grantedBytes, long waitNanos) {
            return new AcquireResult(grantedBytes, false, waitNanos);
        }

        /**
         * 构建经过限流判定发放的结果
         *
         * @param grantedBytes 实授字节数
         * @param waitNanos    累计等待时长（纳秒）
         * @return 限流发放结果
         */
        public static AcquireResult throttled(int grantedBytes, long waitNanos) {
            return new AcquireResult(grantedBytes, true, waitNanos);
        }
    }

    /**
     * 条件等待策略抽象，便于单测注入假时钟推进逻辑而无需真实休眠
     */
    @FunctionalInterface
    interface AwaitStrategy {

        /**
         * 在指定条件上等待至多 {@code waitNanos} 纳秒
         *
         * @param condition 目标条件变量
         * @param waitNanos 请求等待的纳秒数
         * @return 估算剩余等待纳秒数
         * @throws InterruptedException 等待期间线程被中断时抛出
         */
        long awaitNanos(Condition condition, long waitNanos) throws InterruptedException;
    }
}
