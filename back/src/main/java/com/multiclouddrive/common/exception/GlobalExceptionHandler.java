package com.multiclouddrive.common.exception;

import com.multiclouddrive.common.api.ApiResponse;
import com.multiclouddrive.common.api.ErrorCode;
import com.multiclouddrive.security.CredentialCryptoException;
import com.multiclouddrive.vfs.exception.RangeNotSatisfiableException;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.ConstraintViolationException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.BindException;
import org.springframework.validation.FieldError;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.async.AsyncRequestNotUsableException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.io.IOException;
import java.util.Locale;
import java.util.stream.Collectors;

/**
 * 全局异常拦截与统一响应封装
 */
@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {

    /**
     * 凭证加解密异常对外脱敏提示文案
     */
    private static final String CRYPTO_ERROR_CLIENT_MESSAGE = "凭证加解密处理异常，请检查服务端安全配置";

    /**
     * 唯一性或外键冲突对外提示文案
     */
    private static final String CONFLICT_INTEGRITY_MESSAGE = "数据存在唯一性或关联引用冲突，请检查后重试";

    /**
     * 字段约束或长度非法对外提示文案
     */
    private static final String INVALID_DATA_INTEGRITY_MESSAGE = "提交的数据不符合约束要求，请检查后重试";

    /**
     * 上传文件超过大小上限对外提示文案
     */
    private static final String PAYLOAD_TOO_LARGE_CLIENT_MESSAGE = "上传文件大小超出系统允许上限";

    /**
     * 缺失 multipart 文件分片参数对外提示文案
     */
    private static final String MISSING_FILE_PART_MESSAGE = "上传请求缺少必需的文件分片参数";

    /**
     * multipart 请求格式非法对外提示文案
     */
    private static final String INVALID_MULTIPART_MESSAGE = "文件上传请求格式非法或传输中断，请检查 multipart/form-data 请求";

    /**
     * 不支持的请求媒体类型对外提示文案
     */
    private static final String UNSUPPORTED_MEDIA_TYPE_MESSAGE = "请求 Content-Type 不受支持，请检查接口媒体类型要求";

    /**
     * Range 响应头接受单位标识
     */
    private static final String ACCEPT_RANGES_BYTES = "bytes";

    /**
     * 客户端断开连接判定 cause 链遍历深度上限
     */
    private static final int MAX_CAUSE_DEPTH = 16;

    /**
     * 常见客户端主动断开连接异常类名关键字
     */
    private static final String[] CLIENT_ABORT_CLASS_NAMES = {"ClientAbortException", "EofException"};

    /**
     * 常见客户端主动断开连接 IO 异常消息关键字（小写比对或中文原生提示）
     */
    private static final String[] CLIENT_ABORT_MESSAGES = {
        "broken pipe",
        "connection reset",
        "software in your host machine",
        "已建立的连接",
        "强迫关闭"
    };

    @ExceptionHandler(BusinessException.class)
    public ResponseEntity<ApiResponse<Void>> handleBusinessException(BusinessException ex) {
        ErrorCode errorCode = ex.getErrorCode();
        log.warn("业务异常 [{}]: {}", errorCode.getCode(), ex.getMessage());
        return ResponseEntity
            .status(errorCode.getHttpStatus())
            .body(ApiResponse.fail(errorCode, ex.getMessage()));
    }

    @ExceptionHandler({MethodArgumentNotValidException.class, BindException.class})
    public ResponseEntity<ApiResponse<Void>> handleBindException(BindException ex) {
        String message = ex.getBindingResult().getFieldErrors().stream()
            .map(this::formatFieldError)
            .collect(Collectors.joining("; "));
        if (message.isBlank()) {
            message = ErrorCode.BAD_REQUEST.getDefaultMessage();
        }
        return ResponseEntity
            .status(ErrorCode.BAD_REQUEST.getHttpStatus())
            .body(ApiResponse.fail(ErrorCode.BAD_REQUEST, message));
    }

    @ExceptionHandler(ConstraintViolationException.class)
    public ResponseEntity<ApiResponse<Void>> handleConstraintViolation(ConstraintViolationException ex) {
        String message = ex.getConstraintViolations().stream()
            .map(ConstraintViolation::getMessage)
            .collect(Collectors.joining("; "));
        if (message.isBlank()) {
            message = ErrorCode.BAD_REQUEST.getDefaultMessage();
        }
        return ResponseEntity
            .status(ErrorCode.BAD_REQUEST.getHttpStatus())
            .body(ApiResponse.fail(ErrorCode.BAD_REQUEST, message));
    }

    @ExceptionHandler({
        HttpMessageNotReadableException.class,
        MissingServletRequestParameterException.class,
        MethodArgumentTypeMismatchException.class
    })
    public ResponseEntity<ApiResponse<Void>> handleBadRequest(Exception ex) {
        log.warn("请求参数解析失败: {}", ex.getMessage());
        return ResponseEntity
            .status(ErrorCode.BAD_REQUEST.getHttpStatus())
            .body(ApiResponse.fail(ErrorCode.BAD_REQUEST, "请求参数格式非法或缺失必填参数"));
    }

    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<ApiResponse<Void>> handleNoResourceFound() {
        return ResponseEntity
            .status(ErrorCode.NOT_FOUND.getHttpStatus())
            .body(ApiResponse.fail(ErrorCode.NOT_FOUND, "请求的资源不存在"));
    }

    /**
     * 拦截上传文件体积超限异常，返回 HTTP 413 统一响应
     *
     * @param ex 上传体积超限异常
     * @return HTTP 413 错误响应
     */
    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<ApiResponse<Void>> handleMaxUploadSizeExceeded(MaxUploadSizeExceededException ex) {
        log.warn("上传文件超过体积上限: maxUploadSize={}", ex.getMaxUploadSize());
        return ResponseEntity
            .status(ErrorCode.PAYLOAD_TOO_LARGE.getHttpStatus())
            .body(ApiResponse.fail(ErrorCode.PAYLOAD_TOO_LARGE, PAYLOAD_TOO_LARGE_CLIENT_MESSAGE));
    }

    /**
     * 拦截缺失必需 multipart 文件分片异常，返回 HTTP 400 统一响应
     *
     * @param ex 缺失分片异常
     * @return HTTP 400 错误响应
     */
    @ExceptionHandler(MissingServletRequestPartException.class)
    public ResponseEntity<ApiResponse<Void>> handleMissingServletRequestPart(MissingServletRequestPartException ex) {
        log.warn("上传请求缺失必需分片: partName={}", ex.getRequestPartName());
        return ResponseEntity
            .status(ErrorCode.BAD_REQUEST.getHttpStatus())
            .body(ApiResponse.fail(ErrorCode.BAD_REQUEST, MISSING_FILE_PART_MESSAGE));
    }

    /**
     * 拦截非法 multipart 请求或传输中断异常，返回 HTTP 400 统一响应
     *
     * @param ex multipart 解析或传输异常
     * @return HTTP 400 错误响应
     */
    @ExceptionHandler(MultipartException.class)
    public ResponseEntity<ApiResponse<Void>> handleMultipartException(MultipartException ex) {
        log.warn("文件上传请求解析失败: type={}, message={}", ex.getClass().getSimpleName(), ex.getMessage());
        return ResponseEntity
            .status(ErrorCode.BAD_REQUEST.getHttpStatus())
            .body(ApiResponse.fail(ErrorCode.BAD_REQUEST, INVALID_MULTIPART_MESSAGE));
    }

    /**
     * 拦截不受支持的请求媒体类型异常，返回 HTTP 400 统一响应
     *
     * @param ex 媒体类型不支持异常
     * @return HTTP 400 错误响应
     */
    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    public ResponseEntity<ApiResponse<Void>> handleMediaTypeNotSupported(HttpMediaTypeNotSupportedException ex) {
        log.warn("请求媒体类型不受支持: contentType={}", ex.getContentType());
        return ResponseEntity
            .status(ErrorCode.BAD_REQUEST.getHttpStatus())
            .body(ApiResponse.fail(ErrorCode.BAD_REQUEST, UNSUPPORTED_MEDIA_TYPE_MESSAGE));
    }

    /**
     * 拦截凭证加解密异常，服务端记录安全摘要，客户端统一返回脱敏 500 提示
     *
     * @param ex 凭证加解密异常
     * @return 脱敏后的 500 错误响应
     */
    @ExceptionHandler(CredentialCryptoException.class)
    public ResponseEntity<ApiResponse<Void>> handleCredentialCryptoException(CredentialCryptoException ex) {
        log.error("凭证加解密异常: {}", ex.getMessage());
        return ResponseEntity
            .status(ErrorCode.INTERNAL_ERROR.getHttpStatus())
            .body(ApiResponse.fail(ErrorCode.INTERNAL_ERROR, CRYPTO_ERROR_CLIENT_MESSAGE));
    }

    /**
     * 拦截数据库完整性约束异常，按根因 SQLState 精准映射为 409、400 或 500
     *
     * @param ex 数据库完整性约束异常
     * @return 脱敏后的统一错误响应
     */
    @ExceptionHandler(DataIntegrityViolationException.class)
    public ResponseEntity<ApiResponse<Void>> handleDataIntegrityViolation(DataIntegrityViolationException ex) {
        String sqlState = SqlStateUtils.extractSqlState(ex);
        if (SqlStateUtils.isConflictViolation(ex, sqlState)) {
            log.warn("数据库完整性约束冲突: type={}, sqlState={}", ex.getClass().getSimpleName(), sqlState);
            return ResponseEntity
                .status(ErrorCode.CONFLICT.getHttpStatus())
                .body(ApiResponse.fail(ErrorCode.CONFLICT, CONFLICT_INTEGRITY_MESSAGE));
        }
        if (SqlStateUtils.isInvalidDataViolation(sqlState)) {
            log.warn("数据库字段约束校验失败: type={}, sqlState={}", ex.getClass().getSimpleName(), sqlState);
            return ResponseEntity
                .status(ErrorCode.BAD_REQUEST.getHttpStatus())
                .body(ApiResponse.fail(ErrorCode.BAD_REQUEST, INVALID_DATA_INTEGRITY_MESSAGE));
        }
        log.error("未分类数据库完整性异常: type={}, sqlState={}", ex.getClass().getSimpleName(), sqlState);
        return ResponseEntity
            .status(ErrorCode.INTERNAL_ERROR.getHttpStatus())
            .body(ApiResponse.fail(ErrorCode.INTERNAL_ERROR));
    }

    @ExceptionHandler(RangeNotSatisfiableException.class)
    public ResponseEntity<ApiResponse<Void>> handleRangeNotSatisfiable(RangeNotSatisfiableException ex) {
        log.warn("Range 请求不可满足 [416]: totalSize={}, message={}", ex.getTotalSize(), ex.getMessage());
        return ResponseEntity
            .status(ErrorCode.RANGE_NOT_SATISFIABLE.getHttpStatus())
            .header(HttpHeaders.CONTENT_RANGE, ex.toContentRangeHeader())
            .header(HttpHeaders.ACCEPT_RANGES, ACCEPT_RANGES_BYTES)
            .body(ApiResponse.fail(ErrorCode.RANGE_NOT_SATISFIABLE, ex.getMessage()));
    }

    /**
     * 静默处理流式响应期间客户端主动断连（如拖拽视频进度条或取消下载），避免污染错误日志
     *
     * @param ex 异步请求连接不可用异常
     * @return 空响应体（连接已关闭，不再写回 JSON）
     */
    @ExceptionHandler(AsyncRequestNotUsableException.class)
    public ResponseEntity<Void> handleAsyncRequestNotUsable(AsyncRequestNotUsableException ex) {
        log.debug("客户端已主动断开流式连接: message={}", ex.getMessage());
        return null;
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiResponse<Void>> handleUnexpectedException(Exception ex) {
        if (isClientAbort(ex)) {
            log.debug("检测到客户端主动断开连接: type={}, message={}", ex.getClass().getSimpleName(), ex.getMessage());
            return null;
        }
        log.error("未捕获系统异常", ex);
        return ResponseEntity
            .status(ErrorCode.INTERNAL_ERROR.getHttpStatus())
            .body(ApiResponse.fail(ErrorCode.INTERNAL_ERROR));
    }

    /**
     * 判断异常或其原因链是否属于客户端主动断开连接
     *
     * @param throwable 待判定异常
     * @return 属于客户端断连时返回 {@code true}，否则返回 {@code false}
     */
    public static boolean isClientAbort(Throwable throwable) {
        Throwable cursor = throwable;
        int depth = 0;
        while (cursor != null && depth < MAX_CAUSE_DEPTH) {
            if (cursor instanceof AsyncRequestNotUsableException) {
                return true;
            }
            String className = cursor.getClass().getSimpleName();
            for (String abortClass : CLIENT_ABORT_CLASS_NAMES) {
                if (className.contains(abortClass)) {
                    return true;
                }
            }
            if (cursor instanceof IOException && cursor.getMessage() != null) {
                String lowerMessage = cursor.getMessage().toLowerCase(Locale.ROOT);
                for (String abortMessage : CLIENT_ABORT_MESSAGES) {
                    if (lowerMessage.contains(abortMessage)) {
                        return true;
                    }
                }
            }
            cursor = cursor.getCause();
            depth++;
        }
        return false;
    }

    private String formatFieldError(FieldError fieldError) {
        String defaultMessage = fieldError.getDefaultMessage();
        return fieldError.getField() + ": " + (defaultMessage != null ? defaultMessage : "非法值");
    }
}
