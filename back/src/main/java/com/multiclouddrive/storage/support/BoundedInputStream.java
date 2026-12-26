package com.multiclouddrive.storage.support;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Objects;

/**
 * 限制最大可读字节数的输入流包装器，用于防止远端存储返回超出请求 Range 区间长度的字节
 */
public final class BoundedInputStream extends FilterInputStream {

    /**
     * 输入流读取结束标识
     */
    private static final int EOF = -1;

    /**
     * 剩余允许读取的最大字节数
     */
    private long remaining;

    /**
     * 构造上界受限输入流
     *
     * @param delegate 底层输入流，不能为空
     * @param maxBytes 允许读取的最大字节数，必须大于等于 0
     */
    public BoundedInputStream(InputStream delegate, long maxBytes) {
        super(Objects.requireNonNull(delegate, "底层输入流不能为空"));
        if (maxBytes < 0L) {
            throw new IllegalArgumentException("最大可读字节数不能为负数");
        }
        this.remaining = maxBytes;
    }

    @Override
    public int read() throws IOException {
        if (remaining <= 0L) {
            return EOF;
        }
        int value = super.read();
        if (value != EOF) {
            remaining--;
        }
        return value;
    }

    @Override
    public int read(byte[] b, int off, int len) throws IOException {
        Objects.checkFromIndexSize(off, len, b.length);
        if (len == 0) {
            return 0;
        }
        if (remaining <= 0L) {
            return EOF;
        }
        int toRead = (int) Math.min(len, remaining);
        int read = super.read(b, off, toRead);
        if (read > 0) {
            remaining -= read;
        }
        return read;
    }

    @Override
    public long skip(long n) throws IOException {
        if (n <= 0L || remaining <= 0L) {
            return 0L;
        }
        long skipped = super.skip(Math.min(n, remaining));
        if (skipped > 0L) {
            remaining -= skipped;
        }
        return skipped;
    }

    @Override
    public int available() throws IOException {
        return (int) Math.min(super.available(), remaining);
    }

    @Override
    public boolean markSupported() {
        return false;
    }

    @Override
    public synchronized void mark(int readlimit) {
        // 不支持 mark/reset，避免重置后破坏 remaining 计数
    }

    @Override
    public synchronized void reset() throws IOException {
        throw new IOException("不支持 mark/reset 操作");
    }
}
