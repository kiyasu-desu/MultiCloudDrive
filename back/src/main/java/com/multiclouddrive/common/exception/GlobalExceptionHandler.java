package com.multiclouddrive.common.exception;

import com.multiclouddrive.common.api.ApiResponse;
import com.multiclouddrive.common.api.ErrorCode;
import com.multiclouddrive.security.CredentialCryptoException;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.ConstraintViolationException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.BindException;
import org.springframework.validation.FieldError;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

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

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiResponse<Void>> handleUnexpectedException(Exception ex) {
        log.error("未捕获系统异常", ex);
        return ResponseEntity
            .status(ErrorCode.INTERNAL_ERROR.getHttpStatus())
            .body(ApiResponse.fail(ErrorCode.INTERNAL_ERROR));
    }

    private String formatFieldError(FieldError fieldError) {
        String defaultMessage = fieldError.getDefaultMessage();
        return fieldError.getField() + ": " + (defaultMessage != null ? defaultMessage : "非法值");
    }
}
