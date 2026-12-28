package com.multiclouddrive.vfs.support;

import com.multiclouddrive.vfs.support.FileHashSupport.FileHashResult;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.util.Objects;

/**
 * 单遍恒定内存流式双哈希输入流包装器
 *
 * <p>仅维护固定 8 KB 头部缓冲与 4 KB 尾部环形缓冲（单请求堆开销恒定约 12 KB），
 * 可在流式透传至 {@code StorageAdapter.upload} 的同时完成全量 {@code sha256} 与 {@code quick_hash} 计算。
 */
public final class HashingUploadInputStream extends FilterInputStream {

    /**
     * 输入流读取结束标识
     */
    private static final int EOF = -1;

    /**
     * 单字节复用缓冲区长度
     */
    private static final int SINGLE_BYTE_LENGTH = 1;

    /**
     * 跳过字节时使用的固定消费缓冲区大小（4 KB）
     */
    private static final int SKIP_DISCARD_BUFFER_SIZE = FileHashSupport.QUICK_HASH_SEGMENT_BYTES;

    /**
     * 全量 {@code SHA-256} 摘要器
     */
    private final MessageDigest fullSha256Digest = FileHashSupport.newSha256Digest();

    /**
     * 固定 8 KB 头部缓冲区（兼顾小文件全量 {@code quick_hash} 与大文件前 4 KB）
     */
    private final byte[] headBuffer = new byte[FileHashSupport.QUICK_HASH_FULL_THRESHOLD_BYTES];

    /**
     * 固定 4 KB 尾部环形缓冲区（保存大文件最近读取的末尾 4096 字节）
     */
    private final byte[] tailRingBuffer = new byte[FileHashSupport.QUICK_HASH_SEGMENT_BYTES];

    /**
     * 单字节读取复用数组，避免逐字节读取产生额外临时对象
     */
    private final byte[] singleByteBuffer = new byte[SINGLE_BYTE_LENGTH];

    /**
     * 头部缓冲区已填充字节数
     */
    private int headFilled;

    /**
     * 尾部环形缓冲区下一个写入下标
     */
    private int tailWritePos;

    /**
     * 累计已读取的字节总数
     */
    private long bytesRead;

    /**
     * 摘要结算后的缓存结果（保障 {@link #finish()} 幂等）
     */
    private FileHashResult cachedResult;

    /**
     * 构造单遍双哈希输入流包装器
     *
     * @param delegate 底层输入流，不能为空
     */
    public HashingUploadInputStream(InputStream delegate) {
        super(Objects.requireNonNull(delegate, "底层输入流不能为空"));
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public int read() throws IOException {
        ensureNotFinished();
        int value = super.read();
        if (value != EOF) {
            singleByteBuffer[0] = (byte) value;
            recordBytes(singleByteBuffer, 0, SINGLE_BYTE_LENGTH);
        }
        return value;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public int read(byte[] b, int off, int len) throws IOException {
        ensureNotFinished();
        Objects.checkFromIndexSize(off, len, b.length);
        if (len == 0) {
            return 0;
        }
        int read = super.read(b, off, len);
        if (read > 0) {
            recordBytes(b, off, read);
        }
        return read;
    }

    /**
     * 通过自身 {@link #read(byte[], int, int)} 消费待跳过字节，确保跳过内容仍纳入双哈希与长度统计
     *
     * @param n 期望跳过的字节数
     * @return 实际跳过并纳入哈希计算的字节数
     * @throws IOException 读取底层流异常或流已结算时抛出
     */
    @Override
    public long skip(long n) throws IOException {
        ensureNotFinished();
        if (n <= 0L) {
            return 0L;
        }
        byte[] discard = new byte[SKIP_DISCARD_BUFFER_SIZE];
        long remaining = n;
        long totalSkipped = 0L;
        while (remaining > 0L) {
            int chunk = (int) Math.min(discard.length, remaining);
            int read = read(discard, 0, chunk);
            if (read == EOF) {
                break;
            }
            totalSkipped += read;
            remaining -= read;
        }
        return totalSkipped;
    }

    /**
     * 固定返回 {@code false}，防止下游 SDK 回退流位置破坏单遍摘要一致性
     *
     * @return 恒为 {@code false}
     */
    @Override
    public boolean markSupported() {
        return false;
    }

    /**
     * 空操作，因不支持 {@code mark/reset} 语义
     *
     * @param readlimit 预读上限（忽略）
     */
    @Override
    public synchronized void mark(int readlimit) {
        // 不支持 mark/reset，避免重置后破坏单遍双哈希状态
    }

    /**
     * 始终抛出异常，禁止重置流位置
     *
     * @throws IOException 始终抛出
     */
    @Override
    public synchronized void reset() throws IOException {
        throw new IOException("HashingUploadInputStream 不支持 mark/reset 操作");
    }

    /**
     * 获取当前累计已读取的字节总数
     *
     * @return 累计读取字节数
     */
    public long getBytesRead() {
        return bytesRead;
    }

    /**
     * 结算并返回本次流式读取的字节数与双哈希结果（幂等，可重复调用）
     *
     * <p>调用本方法后禁止继续从当前包装流读取数据；0 字节文件支持不调用 {@code read()} 直接结算。
     *
     * @return 不可变的双哈希结算结果
     */
    public FileHashResult finish() {
        if (cachedResult != null) {
            return cachedResult;
        }
        String sha256 = FileHashSupport.toLowerHex(fullSha256Digest.digest());
        String quickHash;
        if (bytesRead <= FileHashSupport.QUICK_HASH_FULL_THRESHOLD_BYTES) {
            quickHash = FileHashSupport.computeQuickHashForSmallFile(headBuffer, headFilled, bytesRead);
        } else {
            quickHash = FileHashSupport.computeQuickHashFromHeadAndRing(
                headBuffer,
                tailRingBuffer,
                tailWritePos,
                bytesRead
            );
        }
        cachedResult = new FileHashResult(bytesRead, quickHash, sha256);
        return cachedResult;
    }

    private void recordBytes(byte[] buffer, int off, int len) {
        fullSha256Digest.update(buffer, off, len);
        if (headFilled < headBuffer.length) {
            int copyToHead = Math.min(len, headBuffer.length - headFilled);
            System.arraycopy(buffer, off, headBuffer, headFilled, copyToHead);
            headFilled += copyToHead;
        }
        appendToTailRing(buffer, off, len);
        bytesRead += len;
    }

    private void appendToTailRing(byte[] buffer, int off, int len) {
        int ringLength = tailRingBuffer.length;
        if (len >= ringLength) {
            System.arraycopy(buffer, off + len - ringLength, tailRingBuffer, 0, ringLength);
            tailWritePos = 0;
            return;
        }
        int remainingToEnd = ringLength - tailWritePos;
        if (len <= remainingToEnd) {
            System.arraycopy(buffer, off, tailRingBuffer, tailWritePos, len);
        } else {
            System.arraycopy(buffer, off, tailRingBuffer, tailWritePos, remainingToEnd);
            System.arraycopy(buffer, off + remainingToEnd, tailRingBuffer, 0, len - remainingToEnd);
        }
        tailWritePos = (tailWritePos + len) % ringLength;
    }

    private void ensureNotFinished() throws IOException {
        if (cachedResult != null) {
            throw new IOException("哈希流已完成摘要结算，禁止继续读取");
        }
    }
}
