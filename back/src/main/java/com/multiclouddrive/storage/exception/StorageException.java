package com.multiclouddrive.storage.exception;

import com.multiclouddrive.common.api.ErrorCode;
import com.multiclouddrive.common.exception.BusinessException;

import java.io.Serial;

/**
 * 异构存储适配层业务异常，统一映射至 {@link ErrorCode}
 */
public class StorageException extends BusinessException {

    /**
     * 序列化版本号
     */
    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * 使用错误码与提示消息构造存储异常
     *
     * @param errorCode 业务错误码
     * @param message   面向调用方的脱敏提示消息
     */
    public StorageException(ErrorCode errorCode, String message) {
        super(errorCode, message);
    }

    /**
     * 使用错误码、提示消息与根因异常构造存储异常
     *
     * @param errorCode 业务错误码
     * @param message   面向调用方的脱敏提示消息
     * @param cause     根因异常，为 {@code null} 时不设置
     */
    public StorageException(ErrorCode errorCode, String message, Throwable cause) {
        super(errorCode, message);
        if (cause != null) {
            initCause(cause);
        }
    }

    /**
     * 构造参数或路径非法异常（HTTP 400）
     *
     * @param message 错误描述
     * @return 存储异常实例
     */
    public static StorageException badRequest(String message) {
        return new StorageException(ErrorCode.BAD_REQUEST, message);
    }

    /**
     * 构造目标文件或对象不存在异常（HTTP 404）
     *
     * @param message 错误描述
     * @return 存储异常实例
     */
    public static StorageException notFound(String message) {
        return new StorageException(ErrorCode.NOT_FOUND, message);
    }

    /**
     * 构造外部存储源不可达异常（HTTP 503）
     *
     * @param message 错误描述
     * @return 存储异常实例
     */
    public static StorageException unavailable(String message) {
        return new StorageException(ErrorCode.STORAGE_UNAVAILABLE, message);
    }

    /**
     * 构造外部存储源不可达异常并保留根因（HTTP 503）
     *
     * @param message 错误描述
     * @param cause   根因异常
     * @return 存储异常实例
     */
    public static StorageException unavailable(String message, Throwable cause) {
        return new StorageException(ErrorCode.STORAGE_UNAVAILABLE, message, cause);
    }
}
