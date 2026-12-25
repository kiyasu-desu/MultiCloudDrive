package com.multiclouddrive.storage.model;

import com.multiclouddrive.storage.exception.StorageException;

import java.util.Locale;

/**
 * 支持的异构存储源类型枚举，取值与数据库 {@code storage_source.source_type} 约束一致
 */
public enum StorageType {

    /**
     * 本地磁盘目录存储
     */
    LOCAL,

    /**
     * S3 / MinIO 对象存储
     */
    S3,

    /**
     * WebDAV / OpenList 桥接存储
     */
    WEBDAV;

    /**
     * 将外部字符串编码解析为存储源类型枚举
     *
     * @param code 存储源类型编码（忽略大小写与首尾空白）
     * @return 对应的 {@link StorageType} 枚举值
     * @throws StorageException 编码为空或不被支持时抛出
     */
    public static StorageType fromCode(String code) {
        if (code == null || code.isBlank()) {
            throw StorageException.badRequest("存储源类型不能为空");
        }
        String normalized = code.trim().toUpperCase(Locale.ROOT);
        for (StorageType type : values()) {
            if (type.name().equals(normalized)) {
                return type;
            }
        }
        throw StorageException.badRequest("不支持的存储源类型: " + code.trim());
    }
}
