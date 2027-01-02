package com.multiclouddrive.throttle.core;

import com.multiclouddrive.throttle.core.DynamicTokenBucket.AcquireResult;
import com.multiclouddrive.throttle.model.TransferContext;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 统一流式带宽限流装饰器
 *
 * <p>对底层 {@link InputStream} 的读取与跳过操作统一经过 {@link StreamGovernor} 申请令牌、
 * 回报实际传输字节与等待时长，并在短读、EOF 或读取异常时精确退还未使用配额；
 * 通过幂等 {@link #close()} 确保活动流计数仅回收一次，不支持 {@code mark/reset}。</p>
 */
public final class ThrottledInputStream extends FilterInputStream {

    /**
     * 流结束返回值
     */
    private static final int EOF = -1;

    /**
     * 零计数整型常量
     */
    private static final int ZERO_COUNT = 0;

    /**
     * 零字节长整型常量
     */
    private static final long ZERO_BYTES_LONG = 0L;

    /**
     * 单字节读取复用缓冲区大小
     */
    private static final int SINGLE_BYTE_BUFFER_SIZE = 1;

    /**
     * 单字节转无符号整型掩码
     */
    private static final int BYTE_MASK = 0xFF;

    /**
     * {@link #skip(long)} 丢弃缓冲区上限（4 KiB）
     */
    private static final int SKIP_DISCARD_BUFFER_SIZE = 4_096;

    /**
     * 访问已关闭流时的异常消息
     */
    private static final String CLOSED_STREAM_MESSAGE = "限流输入流已关闭";

    /**
     * 等待限流令牌被中断时的异常消息
     */
    private static final String INTERRUPTED_WAIT_MESSAGE = "带宽限流等待被中断";

    /**
     * 调用不支持的 {@code reset()} 方法时的异常消息
     */
    private static final String RESET_UNSUPPORTED_MESSAGE = "ThrottledInputStream 不支持 mark/reset 操作";

    /**
     * 本次数据流的传输限流上下文
     */
    private final TransferContext context;

    /**
     * 限流令牌申请、退还与观测回调控制器
     */
    private final StreamGovernor governor;

    /**
     * 供单字节 {@link #read()} 复用的 1 字节缓冲区
     */
    private final byte[] singleByteBuffer = new byte[SINGLE_BYTE_BUFFER_SIZE];

    /**
     * 关流幂等标记，确保 {@link StreamGovernor#onStreamClosed(TransferContext)} 仅触发一次
     */
    private final AtomicBoolean closed = new AtomicBoolean(false);

    /**
     * 底层流是否已读取到 EOF 标记，用于在 EOF 后短路跳过令牌申请
     */
    private boolean eofReached;

    /**
     * 构造统一流式限流输入流装饰器
     *
     * @param delegate 被装饰的底层输入流，不能为空
     * @param context  本次传输的限流上下文，不能为空
     * @param governor 限流令牌与观测控制器，不能为空
     * @throws NullPointerException 任一参数为空时抛出
     */
    public ThrottledInputStream(InputStream delegate, TransferContext context, StreamGovernor governor) {
        super(Objects.requireNonNull(delegate, "底层输入流不能为空"));
        this.context = Objects.requireNonNull(context, "传输上下文不能为空");
        this.governor = Objects.requireNonNull(governor, "限流控制器不能为空");
    }

    /**
     * 读取单个字节并按无符号值返回（{@code 0..255}）；抵达流末尾时返回 {@code -1}
     *
     * @return 读取到的无符号字节值，或 {@code -1} 表示流结束
     * @throws IOException                底层流读取失败、流已关闭、等待被中断或底层异常返回非预期字节数时抛出
     * @throws ThrottleInterruptedException 限流等待期间线程被中断时抛出
     */
    @Override
    public int read() throws IOException {
        int readBytes = read(this.singleByteBuffer, ZERO_COUNT, SINGLE_BYTE_BUFFER_SIZE);
        if (readBytes == EOF) {
            return EOF;
        }
        if (readBytes == SINGLE_BYTE_BUFFER_SIZE) {
            return this.singleByteBuffer[ZERO_COUNT] & BYTE_MASK;
        }
        throw new IOException("单字节读取返回非预期字节数: " + readBytes);
    }

    /**
     * 从底层流中按限流配额读取至多 {@code len} 个字节写入目标数组
     *
     * @param b   目标字节数组，不能为空
     * @param off 写入起始偏移量
     * @param len 最大请求读取字节数
     * @return 实际读取字节数；抵达流末尾时返回 {@code -1}
     * @throws NullPointerException       {@code b} 为空时抛出
     * @throws IndexOutOfBoundsException  {@code off} 或 {@code len} 越界时抛出
     * @throws IllegalStateException      限流控制器返回空结果或限流模式下授予字节数非正时抛出
     * @throws ThrottleInterruptedException 限流等待期间线程被中断时抛出
     * @throws IOException                流已关闭或底层读取发生 I/O 错误时抛出
     */
    @Override
    public int read(byte[] b, int off, int len) throws IOException {
        Objects.requireNonNull(b, "目标字节数组不能为空");
        Objects.checkFromIndexSize(off, len, b.length);
        ensureOpen();
        if (len == ZERO_COUNT) {
            return ZERO_COUNT;
        }
        if (this.eofReached) {
            return EOF;
        }

        AcquireResult acquireResult;
        try {
            acquireResult = this.governor.acquire(this.context, len);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new ThrottleInterruptedException(INTERRUPTED_WAIT_MESSAGE, ex);
        }
        if (acquireResult == null) {
            throw new IllegalStateException("限流令牌申请结果不能为空");
        }
        if (acquireResult.waitNanos() > ZERO_BYTES_LONG) {
            this.governor.recordWaitNanos(this.context, acquireResult.waitNanos());
        }

        boolean throttled = acquireResult.throttled();
        int grantedBytes = acquireResult.grantedBytes();
        int toRead;
        if (throttled) {
            if (grantedBytes <= ZERO_COUNT) {
                throw new IllegalStateException("限流模式下授予字节数必须为正数");
            }
            toRead = Math.min(len, grantedBytes);
        } else {
            toRead = len;
        }

        int actualRead;
        try {
            actualRead = this.in.read(b, off, toRead);
        } catch (Throwable ex) {
            if (throttled && grantedBytes > ZERO_COUNT) {
                refundQuietly(grantedBytes, ex);
            }
            throw ex;
        }

        if (actualRead == EOF) {
            this.eofReached = true;
            if (throttled && grantedBytes > ZERO_COUNT) {
                this.governor.refund(this.context, grantedBytes);
            }
            return EOF;
        }
        if (actualRead > ZERO_COUNT) {
            if (throttled && actualRead < grantedBytes) {
                this.governor.refund(this.context, grantedBytes - actualRead);
            }
            this.governor.recordTransferredBytes(this.context, actualRead);
            return actualRead;
        }
        if (throttled && grantedBytes > ZERO_COUNT) {
            this.governor.refund(this.context, grantedBytes);
        }
        return ZERO_COUNT;
    }

    /**
     * 按分片委托 {@link #read(byte[], int, int)} 跳过至多 {@code n} 字节，确保跳过流量同样受限流与观测约束
     *
     * @param n 期望跳过的字节数，小于等于 {@code 0} 时直接返回 {@code 0}
     * @return 实际跳过的字节数
     * @throws IOException                流已关闭或底层读取失败时抛出
     * @throws ThrottleInterruptedException 限流等待期间线程被中断时抛出
     */
    @Override
    public long skip(long n) throws IOException {
        ensureOpen();
        if (n <= ZERO_BYTES_LONG || this.eofReached) {
            return ZERO_BYTES_LONG;
        }
        byte[] discard = new byte[(int) Math.min(SKIP_DISCARD_BUFFER_SIZE, n)];
        long remaining = n;
        long totalSkipped = ZERO_BYTES_LONG;
        while (remaining > ZERO_BYTES_LONG) {
            int toRead = (int) Math.min(discard.length, remaining);
            int readBytes = read(discard, ZERO_COUNT, toRead);
            if (readBytes <= ZERO_COUNT) {
                break;
            }
            totalSkipped += readBytes;
            remaining -= readBytes;
        }
        return totalSkipped;
    }

    /**
     * 声明本装饰器不支持 {@code mark/reset} 操作
     *
     * @return 恒返回 {@code false}
     */
    @Override
    public boolean markSupported() {
        return false;
    }

    /**
     * 空操作，因本装饰器不支持 {@code mark/reset}
     *
     * @param readlimit 忽略的标记预读上限参数
     */
    @Override
    public void mark(int readlimit) {
        // 不支持 mark/reset，保持空操作
    }

    /**
     * 固定抛出不支持异常，因本装饰器不支持 {@code mark/reset}
     *
     * @throws IOException 恒抛出表示不支持 {@code mark/reset} 的异常
     */
    @Override
    public void reset() throws IOException {
        throw new IOException(RESET_UNSUPPORTED_MESSAGE);
    }

    /**
     * 关闭底层输入流并幂等通知 {@link StreamGovernor#onStreamClosed(TransferContext)}
     *
     * <p>即使底层 {@code close()} 抛出异常或本方法被重复调用，关闭回调仍严格执行一次。</p>
     *
     * @throws IOException 底层输入流关闭失败时抛出
     */
    @Override
    public void close() throws IOException {
        try {
            super.close();
        } finally {
            if (this.closed.compareAndSet(false, true)) {
                this.governor.onStreamClosed(this.context);
            }
        }
    }

    /**
     * 校验当前流尚未关闭
     *
     * @throws IOException 流已关闭时抛出
     */
    private void ensureOpen() throws IOException {
        if (this.closed.get()) {
            throw new IOException(CLOSED_STREAM_MESSAGE);
        }
    }

    /**
     * 在主异常传播路径上安全退还未使用令牌；若退还过程抛出异常则挂载为 suppressed，避免掩盖主异常
     *
     * @param unusedBytes 需退还的字节数
     * @param primaryEx   正在传播的主异常
     */
    private void refundQuietly(int unusedBytes, Throwable primaryEx) {
        try {
            this.governor.refund(this.context, unusedBytes);
        } catch (RuntimeException | Error refundEx) {
            primaryEx.addSuppressed(refundEx);
        }
    }

    /**
     * 流式限流控制器回调契约，解耦 {@link ThrottledInputStream} 与具体限流调度及观测实现
     */
    public interface StreamGovernor {

        /**
         * 为指定传输上下文申请字节配额
         *
         * @param context        传输上下文
         * @param requestedBytes 请求字节数
         * @return 令牌申请结果，不可为 {@code null}
         * @throws InterruptedException 等待令牌期间线程被中断时抛出
         */
        AcquireResult acquire(TransferContext context, int requestedBytes) throws InterruptedException;

        /**
         * 退还因短读、EOF 或异常而未实际消耗的字节配额
         *
         * @param context     传输上下文
         * @param unusedBytes 未消耗的字节数
         */
        void refund(TransferContext context, int unusedBytes);

        /**
         * 上报本次实际读取并传输成功的字节数
         *
         * @param context 传输上下文
         * @param bytes   实际传输字节数
         */
        void recordTransferredBytes(TransferContext context, int bytes);

        /**
         * 上报本次令牌申请所经历的阻塞等待耗时（纳秒）
         *
         * @param context   传输上下文
         * @param waitNanos 阻塞等待时长（纳秒）
         */
        void recordWaitNanos(TransferContext context, long waitNanos);

        /**
         * 通知该传输流已完成关闭，用于释放活动流计数或清理资源
         *
         * @param context 传输上下文
         */
        void onStreamClosed(TransferContext context);
    }
}
