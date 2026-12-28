package com.multiclouddrive.vfs.dto;

import com.multiclouddrive.storage.model.HealthStatus;
import com.multiclouddrive.storage.model.StorageType;
import com.multiclouddrive.vfs.entity.VirtualNode;
import com.multiclouddrive.vfs.model.VfsNodeProjection;
import com.multiclouddrive.vfs.model.VirtualNodeType;

import java.time.Instant;
import java.util.Objects;

/**
 * 虚拟节点脱敏响应视图对象，不含底层凭证与物理对象键
 *
 * @param id                  虚拟节点主键 ID
 * @param parentId            父节点 ID（{@code 0} 表示逻辑根目录）
 * @param nodeType            节点类型（{@code DIR} / {@code FILE}）
 * @param name                节点名称
 * @param logicalPath         完整逻辑虚拟路径
 * @param fileSize            文件字节大小（目录节点为 {@code null}）
 * @param mimeType            标准 MIME 类型（目录节点为 {@code null}）
 * @param storageSourceId     所属存储源 ID（目录节点为 {@code null}）
 * @param storageSourceName   所属存储源展示名称（目录节点为 {@code null}）
 * @param storageSourceType   所属存储源类型（目录节点为 {@code null}）
 * @param storageHealthStatus 所属存储源当前健康状态（目录节点为 {@code null}）
 * @param createdAt           创建时间
 * @param updatedAt           更新时间
 */
public record VfsNodeResponse(
    Long id,
    Long parentId,
    VirtualNodeType nodeType,
    String name,
    String logicalPath,
    Long fileSize,
    String mimeType,
    Long storageSourceId,
    String storageSourceName,
    StorageType storageSourceType,
    HealthStatus storageHealthStatus,
    Instant createdAt,
    Instant updatedAt
) {

    /**
     * 从联表查询投影构建脱敏节点响应对象
     *
     * @param projection 虚拟节点联表查询投影
     * @return 脱敏节点响应对象
     */
    public static VfsNodeResponse from(VfsNodeProjection projection) {
        Objects.requireNonNull(projection, "projection must not be null");
        return new VfsNodeResponse(
            projection.getId(),
            projection.getParentId(),
            projection.getNodeType(),
            projection.getName(),
            projection.getLogicalPath(),
            projection.getFileSize(),
            projection.getMimeType(),
            projection.getStorageSourceId(),
            projection.getStorageSourceName(),
            projection.getStorageSourceType(),
            projection.getStorageHealthStatus(),
            projection.getCreatedAt(),
            projection.getUpdatedAt()
        );
    }

    /**
     * 从虚拟目录实体构建节点响应对象（物理文件相关字段均为 {@code null}）
     *
     * @param directory 虚拟目录实体
     * @return 目录节点响应对象
     */
    public static VfsNodeResponse fromDirectory(VirtualNode directory) {
        Objects.requireNonNull(directory, "directory must not be null");
        return new VfsNodeResponse(
            directory.getId(),
            directory.getParentId(),
            directory.getNodeType(),
            directory.getName(),
            directory.getLogicalPath(),
            null,
            null,
            null,
            null,
            null,
            null,
            directory.getCreatedAt(),
            directory.getUpdatedAt()
        );
    }
}
