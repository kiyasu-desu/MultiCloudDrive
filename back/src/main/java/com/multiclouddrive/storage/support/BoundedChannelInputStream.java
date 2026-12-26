package com.multiclouddrive.storage.support;

import org.jetbrains.annotations.NotNull;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.util.Objects;

/**
 * 基于 {@link SeekableByteChannel} 的定长分片流式输入流，用于本地磁盘 Range 读取
 */
public class BoundedChannelInputStream extends InputStream {

    /**
     * 输入流读取结束标识
     */
    private static final int EOF = -1;

    /**
     * 单字节转无符号整型掩码
     */
    private static final int BYTE_MASK = 0xFF;

    /**
     * 底层可寻址字节通道
     */
    private final SeekableByteChannel channel;

    /**
     * 复用单字节读取缓冲数组
     */
    private final byte[] singleByteBuffer = new byte[1];

    /**
     * 当前剩余允许读取的最大字节数
     */
    private long remainingBytes;

    /**
     * 关闭状态标识
     */
    private boolean closed;

    /**
     * 将底层通道定位至 {@code startOffset} 并限定最多读取 {@code maxBytesToRead} 字节
     *
     * @param channel        底层可寻址字节通道
     * @param startOffset    起始字节偏移（大于等于 0）
     * @param maxBytesToRead 最大可读字节数（大于等于 0）
     * @throws IOException 通道定位失败时抛出
     */
    public BoundedChannelInputStream(SeekableByteChannel channel, long startOffset, long maxBytesToRead)
        throws IOException {
        this.channel = Objects.requireNonNull(channel, "字节通道不能为空");
        if (startOffset < 0L) {
            throw new IllegalArgumentException("起始偏移不能为负数");
        }
        if (maxBytesToRead < 0L) {
            throw new IllegalArgumentException("最大可读字节数不能为负数");
        }
        this.remainingBytes = maxBytesToRead;
        this.channel.position(startOffset);
    }

    @Override
    public int read() throws IOException {
        int count = read(singleByteBuffer, 0, 1);
        return count == EOF ? EOF : (singleByteBuffer[0] & BYTE_MASK);
    }

    @Override
    public int read(@NotNull byte[] b, int off, int len) throws IOException {
        Objects.requireNonNull(b, "目标缓冲区不能为空");
        Objects.checkFromIndexSize(off, len, b.length);
        if (len == 0) {
            return 0;
        }
        if (remainingBytes <= 0L) {
            return EOF;
        }
        int bytesToRead = (int) Math.min(len, remainingBytes);
        int readCount = channel.read(ByteBuffer.wrap(b, off, bytesToRead));
        if (readCount > 0) {
            remainingBytes -= readCount;
        }
        return readCount;
    }

    @Override
    public void close() throws IOException {
        if (!closed) {
            closed = true;
            channel.close();
        }
    }
}
