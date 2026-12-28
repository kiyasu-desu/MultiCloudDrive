package com.multiclouddrive.vfs.model;

import org.springframework.http.HttpStatus;

import java.io.InputStream;
import java.util.Objects;

/**
 * 流式下载或在线预览准备就绪的响应载荷（底层输入流已在返回前打开）
 *
 * @param nodeId          虚拟文件节点 ID
 * @param fileName        逻辑文件名（用于构造 RFC 5987 {@code Content-Disposition}）
 * @param contentType     最终响应媒体类型（内联预览高危类型已完成 XSS 降级）
 * @param httpStatus      HTTP 响应状态码（{@link HttpStatus#OK} 或 {@link HttpStatus#PARTIAL_CONTENT}）
 * @param contentLength   本次响应体字节长度
 * @param totalSize       目标文件完整字节大小
 * @param contentRange    {@code 206} 时的 {@code Content-Range} 响应头值；{@code 200} 时为 {@code null}
 * @param inline          是否内联预览（{@code false} 表示附件下载）
 * @param bufferSizeBytes 流式输出定长缓冲区大小（字节）
 * @param inputStream     待消费并由调用方通过 {@code try-with-resources} 关闭的输入流
 */
public record VfsStreamPayload(
    Long nodeId,
    String fileName,
    String contentType,
    HttpStatus httpStatus,
    long contentLength,
    long totalSize,
    String contentRange,
    Boolean inline,
    int bufferSizeBytes,
    InputStream inputStream
) {

    /**
     * 紧凑构造器，校验核心字段非空与长度参数合法
     */
    public VfsStreamPayload {
        Objects.requireNonNull(nodeId, "nodeId must not be null");
        Objects.requireNonNull(fileName, "fileName must not be null");
        Objects.requireNonNull(contentType, "contentType must not be null");
        Objects.requireNonNull(httpStatus, "httpStatus must not be null");
        Objects.requireNonNull(inline, "inline must not be null");
        Objects.requireNonNull(inputStream, "inputStream must not be null");
        if (contentLength < 0L || totalSize < 0L) {
            throw new IllegalArgumentException("响应长度与文件总大小不能为负数");
        }
        if (bufferSizeBytes <= 0) {
            throw new IllegalArgumentException("流式传输缓冲区大小必须大于 0");
        }
    }
}
