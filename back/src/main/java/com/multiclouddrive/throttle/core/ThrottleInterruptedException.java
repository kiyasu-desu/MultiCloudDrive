package com.multiclouddrive.throttle.core;

import java.io.InterruptedIOException;

/**
 * 带宽限流等待被中断时抛出的专用异常
 *
 * <p>本异常继承 {@link InterruptedIOException}，用于与同样继承自
 * {@link InterruptedIOException} 的 {@link java.net.SocketTimeoutException} 精确区分，
 * 防止上层调用方将主动限流等待中断误判为网络超时并触发错误降级或重试。</p>
 */
public final class ThrottleInterruptedException extends InterruptedIOException {

    /**
     * 序列化版本标识
     */
    private static final long serialVersionUID = 1L;

    /**
     * 使用指定异常说明消息构造限流中断异常
     *
     * @param message 异常说明消息
     */
    public ThrottleInterruptedException(String message) {
        super(message);
    }

    /**
     * 使用指定异常说明消息与根因异常构造限流中断异常
     *
     * @param message 异常说明消息
     * @param cause   触发中断的根因异常，为 {@code null} 时不挂载
     */
    public ThrottleInterruptedException(String message, Throwable cause) {
        super(message);
        if (cause != null) {
            initCause(cause);
        }
    }
}
