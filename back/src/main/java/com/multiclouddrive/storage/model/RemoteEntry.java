package com.multiclouddrive.storage.model;

import java.time.Instant;

/**
 * 远端存储源遍历返回的文件条目元数据
 *
 * @param objectKey    相对于存储源基准路径的规范化对象键
 * @param fileSize     文件精确字节大小
 * @param lastModified 最近修改时间，远端未提供时可为 {@code null}
 * @param mimeType     MIME 类型，未知时可为 {@code null}
 * @param etag         远端 ETag 摘要，不支持时可为 {@code null}
 */
public record RemoteEntry(
    String objectKey,
    Long fileSize,
    Instant lastModified,
    String mimeType,
    String etag
) {
}
