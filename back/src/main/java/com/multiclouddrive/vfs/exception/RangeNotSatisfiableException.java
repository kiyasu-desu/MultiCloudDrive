package com.multiclouddrive.vfs.exception;

import com.multiclouddrive.common.api.ErrorCode;
import com.multiclouddrive.common.exception.BusinessException;

import java.io.Serial;

/**
 * HTTP {@code Range} 请求区间不可满足异常（对应 RFC 9110 {@code 416 Range Not Satisfiable}）
 */
public class RangeNotSatisfiableException extends BusinessException {

    /**
     * 序列化版本号
     */
    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * 零字节容量下限常量
     */
    private static final long ZERO_BYTES = 0L;

    /**
     * 416 响应 {@code Content-Range} 前缀
     */
    private static final String UNSATISFIABLE_CONTENT_RANGE_PREFIX = "bytes */";

    /**
     * 目标资源完整字节大小
     */
    private final long totalSize;

    /**
     * 使用资源总长度构造默认提示的 416 异常
     *
     * @param totalSize 目标资源总字节大小（必须大于等于 0）
     */
    public RangeNotSatisfiableException(long totalSize) {
        this(totalSize, ErrorCode.RANGE_NOT_SATISFIABLE.getDefaultMessage());
    }

    /**
     * 使用资源总长度与自定义提示消息构造 416 异常
     *
     * @param totalSize 目标资源总字节大小（必须大于等于 0）
     * @param message   面向调用方的错误提示文案
     */
    public RangeNotSatisfiableException(long totalSize, String message) {
        super(ErrorCode.RANGE_NOT_SATISFIABLE, message);
        if (totalSize < ZERO_BYTES) {
            throw new IllegalArgumentException("资源总字节数不能为负数");
        }
        this.totalSize = totalSize;
    }

    /**
     * 获取目标资源总字节大小
     *
     * @return 资源总字节大小
     */
    public long getTotalSize() {
        return totalSize;
    }

    /**
     * 构造 RFC 9110 规范的 416 {@code Content-Range} 响应头值
     *
     * @return 形如 {@code bytes *\/<totalSize>} 的响应头值
     */
    public String toContentRangeHeader() {
        return UNSATISFIABLE_CONTENT_RANGE_PREFIX + totalSize;
    }
}
