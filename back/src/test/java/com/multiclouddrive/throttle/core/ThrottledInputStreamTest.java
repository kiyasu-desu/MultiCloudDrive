package com.multiclouddrive.throttle.core;

import com.multiclouddrive.storage.model.StorageType;
import com.multiclouddrive.throttle.core.DynamicTokenBucket.AcquireResult;
import com.multiclouddrive.throttle.core.ThrottledInputStream.StreamGovernor;
import com.multiclouddrive.throttle.model.TransferContext;
import com.multiclouddrive.throttle.model.TransferDirection;
import com.multiclouddrive.throttle.model.TransferPriority;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@link ThrottledInputStream} 与 {@link ThrottleInterruptedException} 全边界单元测试
 */
class ThrottledInputStreamTest {

    /**
     * 标准测试块大小（4 KiB）
     */
    private static final int CHUNK_4_KIB = 4_096;

    /**
     * 单字节无符号最大值（0xFF）
     */
    private static final int UNSIGNED_BYTE_MAX = 255;

    /**
     * 字节掩码
     */
    private static final int BYTE_MASK = 0xFF;

    /**
     * 16 KiB/s 测试限流速率（字节/秒）
     */
    private static final long RATE_16_KIB = 16_384L;

    /**
     * 切片窗口（毫秒）
     */
    private static final int SLICE_WINDOW_MS = 100;

    /**
     * 突发窗口（毫秒）
     */
    private static final int BURST_WINDOW_MS = 250;

    /**
     * 最小切片字节数
     */
    private static final int MIN_SLICE_BYTES = 4_096;

    /**
     * 1 毫秒对应的纳秒数
     */
    private static final long NANOS_PER_MILLI = 1_000_000L;

    /**
     * 默认测试传输上下文
     */
    private static final TransferContext TEST_CONTEXT = TransferContext.of(
            TransferDirection.DOWNLOAD,
            TransferPriority.P0_FOREGROUND,
            StorageType.LOCAL,
            1L
    );

    @Test
    void shouldLimitReadByGrantedBytesReportMetricsAndReturnUnsignedSingleByte() throws Exception {
        byte[] payload = new byte[]{(byte) 0xFF, 0x01, 0x02, 0x03, 0x04, 0x05};
        RecordingGovernor governor = new RecordingGovernor() {
            @Override
            public AcquireResult acquire(TransferContext context, int requestedBytes) throws InterruptedException {
                super.acquire(context, requestedBytes);
                return AcquireResult.throttled(Math.min(requestedBytes, 2), 15L * NANOS_PER_MILLI);
            }
        };

        try (ThrottledInputStream stream = new ThrottledInputStream(
                new ByteArrayInputStream(payload), TEST_CONTEXT, governor
        )) {
            int firstByte = stream.read();
            assertThat(firstByte).isEqualTo(UNSIGNED_BYTE_MAX);

            byte[] buffer = new byte[5];
            int readBytes = stream.read(buffer, 0, buffer.length);
            assertThat(readBytes).isEqualTo(2);
            assertThat(Arrays.copyOf(buffer, readBytes)).containsExactly((byte) 0x01, (byte) 0x02);
        }

        assertThat(governor.requestedBytes).containsExactly(1, 5);
        assertThat(governor.transferredBytes).containsExactly(1, 2);
        assertThat(governor.waitNanos).containsExactly(15L * NANOS_PER_MILLI, 15L * NANOS_PER_MILLI);
        assertThat(governor.refundedBytes).isEmpty();
        assertThat(governor.closeCount).isEqualTo(1);
    }

    @Test
    void shouldReadFullRequestedLengthWithoutRefundWhenUnthrottled() throws Exception {
        byte[] payload = new byte[128];
        Arrays.fill(payload, (byte) 7);
        RecordingGovernor governor = new RecordingGovernor() {
            @Override
            public AcquireResult acquire(TransferContext context, int requestedBytes) throws InterruptedException {
                super.acquire(context, requestedBytes);
                return AcquireResult.unthrottled(requestedBytes, 0L);
            }
        };

        try (ThrottledInputStream stream = new ThrottledInputStream(
                new ByteArrayInputStream(payload), TEST_CONTEXT, governor
        )) {
            byte[] buffer = new byte[128];
            int read = stream.read(buffer, 0, buffer.length);
            assertThat(read).isEqualTo(128);
            assertThat(buffer).isEqualTo(payload);
        }

        assertThat(governor.requestedBytes).containsExactly(128);
        assertThat(governor.transferredBytes).containsExactly(128);
        assertThat(governor.waitNanos).isEmpty();
        assertThat(governor.refundedBytes).isEmpty();
    }

    @Test
    void shouldRefundShortReadAndAllGrantedBytesAtEofThenShortCircuitRepeatedReads() throws Exception {
        AtomicInteger callIndex = new AtomicInteger(0);
        InputStream delegate = new InputStream() {
            @Override
            public int read() {
                return -1;
            }

            @Override
            public int read(byte[] b, int off, int len) {
                int idx = callIndex.getAndIncrement();
                if (idx == 0) {
                    Arrays.fill(b, off, off + 1_000, (byte) 0x2A);
                    return 1_000;
                }
                if (idx == 1) {
                    return 0;
                }
                return -1;
            }
        };
        RecordingGovernor governor = new RecordingGovernor() {
            @Override
            public AcquireResult acquire(TransferContext context, int requestedBytes) throws InterruptedException {
                super.acquire(context, requestedBytes);
                return AcquireResult.throttled(CHUNK_4_KIB, 0L);
            }
        };

        try (ThrottledInputStream stream = new ThrottledInputStream(delegate, TEST_CONTEXT, governor)) {
            byte[] buffer = new byte[CHUNK_4_KIB];
            assertThat(stream.read(buffer, 0, buffer.length)).isEqualTo(1_000);
            assertThat(stream.read(buffer, 0, buffer.length)).isZero();
            assertThat(stream.read(buffer, 0, buffer.length)).isEqualTo(-1);
            // EOF 后重复 read 应直接返回 -1 且不再触发 acquire
            assertThat(stream.read(buffer, 0, buffer.length)).isEqualTo(-1);
            assertThat(stream.read()).isEqualTo(-1);
        }

        assertThat(governor.requestedBytes).containsExactly(CHUNK_4_KIB, CHUNK_4_KIB, CHUNK_4_KIB);
        assertThat(governor.refundedBytes).containsExactly(3_096, CHUNK_4_KIB, CHUNK_4_KIB);
        assertThat(governor.transferredBytes).containsExactly(1_000);
    }

    @Test
    void shouldThrowIoExceptionWhenSingleByteReadGetsZeroFromDelegate() throws Exception {
        InputStream zeroReturningDelegate = new InputStream() {
            @Override
            public int read() {
                return 0;
            }

            @Override
            public int read(byte[] b, int off, int len) {
                return 0;
            }
        };
        RecordingGovernor governor = new RecordingGovernor() {
            @Override
            public AcquireResult acquire(TransferContext context, int requestedBytes) throws InterruptedException {
                super.acquire(context, requestedBytes);
                return AcquireResult.throttled(requestedBytes, 0L);
            }
        };

        try (ThrottledInputStream stream = new ThrottledInputStream(
                zeroReturningDelegate, TEST_CONTEXT, governor
        )) {
            assertThatThrownBy(stream::read)
                    .isInstanceOf(IOException.class);
        }

        assertThat(governor.refundedBytes).containsExactly(1);
        assertThat(governor.transferredBytes).isEmpty();
    }

    @Test
    void shouldRefundFullGrantOnIoExceptionAndRuntimeExceptionWithoutRecordingBytes() throws Exception {
        IOException ioFailure = new IOException("底层读取失败");
        RuntimeException runtimeFailure = new IllegalStateException("底层运行时故障");

        verifyRefundOnReadFailure(ioFailure, false);
        verifyRefundOnReadFailure(runtimeFailure, false);
        verifyRefundOnReadFailure(ioFailure, true);
    }

    @Test
    void shouldRestoreInterruptFlagAndThrowDedicatedThrottleInterruptedException() throws Exception {
        InterruptedException cause = new InterruptedException("等待被中断");
        RecordingGovernor governor = new RecordingGovernor() {
            @Override
            public AcquireResult acquire(TransferContext context, int requestedBytes) throws InterruptedException {
                super.acquire(context, requestedBytes);
                throw cause;
            }
        };

        try (ThrottledInputStream stream = new ThrottledInputStream(
                new ByteArrayInputStream(new byte[16]), TEST_CONTEXT, governor
        )) {
            byte[] buffer = new byte[16];
            try {
                assertThatThrownBy(() -> stream.read(buffer, 0, buffer.length))
                        .isInstanceOf(ThrottleInterruptedException.class)
                        .isNotInstanceOf(SocketTimeoutException.class)
                        .hasCause(cause);
                assertThat(Thread.currentThread().isInterrupted()).isTrue();
            } finally {
                Thread.interrupted();
            }
        }

        ThrottleInterruptedException messageOnly = new ThrottleInterruptedException("限流等待中断");
        assertThat(messageOnly.getMessage()).isEqualTo("限流等待中断");
        assertThat(messageOnly.getCause()).isNull();

        ThrottleInterruptedException withoutCause = new ThrottleInterruptedException("无根因", null);
        assertThat(withoutCause.getCause()).isNull();
    }

    @Test
    void shouldRejectNullOrInvalidAcquireResultFromGovernor() throws Exception {
        RecordingGovernor nullGovernor = new RecordingGovernor() {
            @Override
            public AcquireResult acquire(TransferContext context, int requestedBytes) {
                return null;
            }
        };
        RecordingGovernor zeroGrantGovernor = new RecordingGovernor() {
            @Override
            public AcquireResult acquire(TransferContext context, int requestedBytes) {
                return AcquireResult.throttled(0, 0L);
            }
        };

        try (ThrottledInputStream stream = new ThrottledInputStream(
                new ByteArrayInputStream(new byte[8]), TEST_CONTEXT, nullGovernor
        )) {
            assertThatThrownBy(() -> stream.read(new byte[8], 0, 8))
                    .isInstanceOf(IllegalStateException.class);
        }

        try (ThrottledInputStream stream = new ThrottledInputStream(
                new ByteArrayInputStream(new byte[8]), TEST_CONTEXT, zeroGrantGovernor
        )) {
            assertThatThrownBy(() -> stream.read(new byte[8], 0, 8))
                    .isInstanceOf(IllegalStateException.class);
        }
    }

    @Test
    void shouldThrottleAndAccountSkipIn4KiBChunksAndShortCircuitNonPositiveOrEof() throws Exception {
        int totalSize = CHUNK_4_KIB * 2 + 500;
        byte[] payload = new byte[totalSize];
        RecordingGovernor governor = new RecordingGovernor() {
            @Override
            public AcquireResult acquire(TransferContext context, int requestedBytes) throws InterruptedException {
                super.acquire(context, requestedBytes);
                return AcquireResult.throttled(requestedBytes, 0L);
            }
        };

        try (ThrottledInputStream stream = new ThrottledInputStream(
                new ByteArrayInputStream(payload), TEST_CONTEXT, governor
        )) {
            assertThat(stream.skip(0L)).isZero();
            assertThat(stream.skip(-5L)).isZero();
            assertThat(governor.requestedBytes).isEmpty();

            long skipped = stream.skip(totalSize + 1_000L);
            assertThat(skipped).isEqualTo(totalSize);
            // EOF 后再次 skip 不得调用 acquire
            int callsAtEof = governor.requestedBytes.size();
            assertThat(stream.skip(100L)).isZero();
            assertThat(governor.requestedBytes).hasSize(callsAtEof);
        }

        assertThat(governor.requestedBytes).containsExactly(CHUNK_4_KIB, CHUNK_4_KIB, 1_500, 1_000);
        assertThat(governor.transferredBytes).containsExactly(CHUNK_4_KIB, CHUNK_4_KIB, 500);
        assertThat(governor.refundedBytes).containsExactly(1_000, 1_000);
    }

    @Test
    void shouldValidateArgumentsZeroLengthAndClosedState() throws Exception {
        RecordingGovernor governor = new RecordingGovernor();
        ThrottledInputStream stream = new ThrottledInputStream(
                new ByteArrayInputStream(new byte[]{1, 2, 3}), TEST_CONTEXT, governor
        );

        assertThatThrownBy(() -> stream.read(null, 0, 1)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> stream.read(new byte[4], -1, 1)).isInstanceOf(IndexOutOfBoundsException.class);
        assertThatThrownBy(() -> stream.read(new byte[4], 0, -1)).isInstanceOf(IndexOutOfBoundsException.class);
        assertThatThrownBy(() -> stream.read(new byte[4], 2, 3)).isInstanceOf(IndexOutOfBoundsException.class);

        assertThat(stream.read(new byte[4], 0, 0)).isZero();
        assertThat(governor.requestedBytes).isEmpty();

        stream.close();
        assertThatThrownBy(stream::read).isInstanceOf(IOException.class);
        assertThatThrownBy(() -> stream.read(new byte[4], 0, 2)).isInstanceOf(IOException.class);
        assertThatThrownBy(() -> stream.skip(10L)).isInstanceOf(IOException.class);
        assertThat(governor.requestedBytes).isEmpty();
    }

    @Test
    void shouldInvokeOnStreamClosedStrictlyOnceEvenOnRepeatedOrFailingClose() throws Exception {
        RecordingGovernor normalGovernor = new RecordingGovernor();
        ThrottledInputStream normalStream = new ThrottledInputStream(
                new ByteArrayInputStream(new byte[4]), TEST_CONTEXT, normalGovernor
        );
        normalStream.close();
        normalStream.close();
        assertThat(normalGovernor.closeCount).isEqualTo(1);

        IOException closeFailure = new IOException("底层关闭失败");
        InputStream failingCloseDelegate = new InputStream() {
            @Override
            public int read() {
                return -1;
            }

            @Override
            public void close() throws IOException {
                throw closeFailure;
            }
        };
        RecordingGovernor failingGovernor = new RecordingGovernor();
        ThrottledInputStream failingStream = new ThrottledInputStream(
                failingCloseDelegate, TEST_CONTEXT, failingGovernor
        );
        assertThatThrownBy(failingStream::close).isSameAs(closeFailure);
        assertThatThrownBy(failingStream::close).isSameAs(closeFailure);
        assertThat(failingGovernor.closeCount).isEqualTo(1);
    }

    @Test
    void shouldRejectNullConstructorArgumentsAndDisableMarkReset() throws Exception {
        InputStream delegate = new ByteArrayInputStream(new byte[4]);
        RecordingGovernor governor = new RecordingGovernor();

        assertThatThrownBy(() -> new ThrottledInputStream(null, TEST_CONTEXT, governor))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new ThrottledInputStream(delegate, null, governor))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new ThrottledInputStream(delegate, TEST_CONTEXT, null))
                .isInstanceOf(NullPointerException.class);

        try (ThrottledInputStream stream = new ThrottledInputStream(delegate, TEST_CONTEXT, governor)) {
            assertThat(stream.markSupported()).isFalse();
            assertThatCode(() -> stream.mark(16)).doesNotThrowAnyException();
            assertThatThrownBy(stream::reset).isInstanceOf(IOException.class);
        }
    }

    @Test
    void shouldCollaborateWithRealDynamicTokenBucketAndThroughputMeterUsingFakeClock() throws Exception {
        FakeNanoClock clock = new FakeNanoClock(0L);
        DynamicTokenBucket bucket = new DynamicTokenBucket(
                RATE_16_KIB, SLICE_WINDOW_MS, BURST_WINDOW_MS, MIN_SLICE_BYTES, clock,
                (condition, waitNanos) -> {
                    clock.advanceNanos(waitNanos);
                    return 0L;
                }
        );
        SlidingWindowThroughputMeter meter = new SlidingWindowThroughputMeter(clock);
        StreamGovernor governor = new StreamGovernor() {
            @Override
            public AcquireResult acquire(TransferContext context, int requestedBytes) throws InterruptedException {
                return bucket.acquire(requestedBytes, null);
            }

            @Override
            public void refund(TransferContext context, int unusedBytes) {
                bucket.refund(unusedBytes);
            }

            @Override
            public void recordTransferredBytes(TransferContext context, int bytes) {
                meter.recordBytes(bytes);
            }

            @Override
            public void recordWaitNanos(TransferContext context, long waitNanos) {
                meter.recordWaitNanos(waitNanos);
            }

            @Override
            public void onStreamClosed(TransferContext context) {
                meter.onStreamClosed();
            }
        };

        int payloadSize = 16_384;
        byte[] payload = new byte[payloadSize];
        for (int i = 0; i < payload.length; i++) {
            payload[i] = (byte) (i & BYTE_MASK);
        }

        meter.onStreamOpened();
        assertThat(meter.getActiveStreams()).isEqualTo(1);

        byte[] readAll = new byte[payloadSize];
        int offset = 0;
        try (ThrottledInputStream stream = new ThrottledInputStream(
                new ByteArrayInputStream(payload), TEST_CONTEXT, governor
        )) {
            while (true) {
                int n = stream.read(readAll, offset, Math.min(CHUNK_4_KIB, payloadSize - offset));
                if (n < 0) {
                    break;
                }
                offset += n;
                if (offset == payloadSize) {
                    assertThat(stream.read()).isEqualTo(-1);
                    break;
                }
            }
        }

        assertThat(offset).isEqualTo(payloadSize);
        assertThat(readAll).isEqualTo(payload);
        assertThat(meter.getTotalBytes()).isEqualTo(payloadSize);
        // 16 KiB/s 下初始切片 4 KiB 零等待，剩余 12 KiB 需等待 750ms
        assertThat(meter.getTotalWaitMs()).isEqualTo(750L);
        assertThat(meter.getActiveStreams()).isZero();
    }

    /**
     * 校验底层 read 抛异常时 100% 退还授予令牌，且退还异常挂载为 suppressed 不掩盖主异常
     *
     * @param readFailure     底层读取抛出的主异常
     * @param refundAlsoFails 退还时是否额外抛出运行时异常
     * @throws IOException 关流异常
     */
    private static void verifyRefundOnReadFailure(Throwable readFailure, boolean refundAlsoFails) throws IOException {
        IllegalStateException refundFailure = new IllegalStateException("退还失败");
        InputStream failingDelegate = new InputStream() {
            @Override
            public int read() {
                return -1;
            }

            @Override
            public int read(byte[] b, int off, int len) throws IOException {
                if (readFailure instanceof IOException ioEx) {
                    throw ioEx;
                }
                throw (RuntimeException) readFailure;
            }
        };
        RecordingGovernor governor = new RecordingGovernor() {
            @Override
            public AcquireResult acquire(TransferContext context, int requestedBytes) throws InterruptedException {
                super.acquire(context, requestedBytes);
                return AcquireResult.throttled(CHUNK_4_KIB, 0L);
            }

            @Override
            public void refund(TransferContext context, int unusedBytes) {
                super.refund(context, unusedBytes);
                if (refundAlsoFails) {
                    throw refundFailure;
                }
            }
        };

        try (ThrottledInputStream stream = new ThrottledInputStream(failingDelegate, TEST_CONTEXT, governor)) {
            assertThatThrownBy(() -> stream.read(new byte[CHUNK_4_KIB], 0, CHUNK_4_KIB))
                    .isSameAs(readFailure)
                    .satisfies(ex -> {
                        if (refundAlsoFails) {
                            assertThat(ex.getSuppressed()).containsExactly(refundFailure);
                        } else {
                            assertThat(ex.getSuppressed()).isEmpty();
                        }
                    });
        }

        assertThat(governor.refundedBytes).containsExactly(CHUNK_4_KIB);
        assertThat(governor.transferredBytes).isEmpty();
    }

    /**
     * 记录全部回调参数的测试用 {@link StreamGovernor} 桩实现
     */
    private static class RecordingGovernor implements StreamGovernor {

        /**
         * 每次申请的字节数记录
         */
        final List<Integer> requestedBytes = new ArrayList<>();

        /**
         * 每次退还的字节数记录
         */
        final List<Integer> refundedBytes = new ArrayList<>();

        /**
         * 每次上报的实际传输字节数记录
         */
        final List<Integer> transferredBytes = new ArrayList<>();

        /**
         * 每次上报的等待纳秒数记录
         */
        final List<Long> waitNanos = new ArrayList<>();

        /**
         * 关流回调累计次数
         */
        int closeCount;

        @Override
        public AcquireResult acquire(TransferContext context, int requested) throws InterruptedException {
            assertThat(context).isSameAs(TEST_CONTEXT);
            this.requestedBytes.add(requested);
            return AcquireResult.unthrottled(requested, 0L);
        }

        @Override
        public void refund(TransferContext context, int unused) {
            assertThat(context).isSameAs(TEST_CONTEXT);
            this.refundedBytes.add(unused);
        }

        @Override
        public void recordTransferredBytes(TransferContext context, int bytes) {
            assertThat(context).isSameAs(TEST_CONTEXT);
            this.transferredBytes.add(bytes);
        }

        @Override
        public void recordWaitNanos(TransferContext context, long wait) {
            assertThat(context).isSameAs(TEST_CONTEXT);
            this.waitNanos.add(wait);
        }

        @Override
        public void onStreamClosed(TransferContext context) {
            assertThat(context).isSameAs(TEST_CONTEXT);
            this.closeCount++;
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
