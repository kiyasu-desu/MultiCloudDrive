package com.multiclouddrive.common.api;

import org.springframework.http.HttpStatus;

/**
 * 统一业务错误码定义，与 HTTP 状态码对应
 */
public enum ErrorCode {

    SUCCESS(200, HttpStatus.OK, "success"),
    BAD_REQUEST(400, HttpStatus.BAD_REQUEST, "请求参数非法或校验未通过"),
    NOT_FOUND(404, HttpStatus.NOT_FOUND, "节点或资源不存在"),
    CONFLICT(409, HttpStatus.CONFLICT, "重名或状态冲突"),
    PAYLOAD_TOO_LARGE(413, HttpStatus.PAYLOAD_TOO_LARGE, "上传文件大小超出系统限制"),
    RANGE_NOT_SATISFIABLE(416, HttpStatus.REQUESTED_RANGE_NOT_SATISFIABLE, "请求的字节范围不可满足"),
    INTERNAL_ERROR(500, HttpStatus.INTERNAL_SERVER_ERROR, "系统内部异常"),
    STORAGE_UNAVAILABLE(503, HttpStatus.SERVICE_UNAVAILABLE, "外部存储源不可达");

    private final int code;
    private final HttpStatus httpStatus;
    private final String defaultMessage;

    ErrorCode(int code, HttpStatus httpStatus, String defaultMessage) {
        this.code = code;
        this.httpStatus = httpStatus;
        this.defaultMessage = defaultMessage;
    }

    public int getCode() {
        return code;
    }

    public HttpStatus getHttpStatus() {
        return httpStatus;
    }

    public String getDefaultMessage() {
        return defaultMessage;
    }
}
