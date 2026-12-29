package com.multiclouddrive.recycle.dto;

import com.multiclouddrive.recycle.model.RecycledNodeProjection;
import com.multiclouddrive.storage.model.HealthStatus;
import com.multiclouddrive.storage.model.StorageType;
import com.multiclouddrive.vfs.model.VirtualNodeType;

import java.time.Instant;
import java.util.Objects;

/**
 * 虚拟回收站顶层条目脱敏响应对象
 *
 * @param id                      虚拟节点主键 ID
 * @param nodeType                节点类型（{@code DIR} / {@code FILE}）
 * @param name                    节点名称
 * @param logicalPath             删除前完整逻辑虚拟路径
 * @param originalParentId        软删除前原父目录 ID
 * @param originalParentAvailable 原父目录当前是否仍处于可达的 {@code ACTIVE} 状态
 * @param deletedAt               移入虚拟回收站时间
 * @param fileSize                文件字节大小（目录节点为 {@code null}）
 * @param mimeType                标准 MIME 类型（目录节点为 {@code null}）
 * @param storageSourceId         所属存储源 ID（目录节点为 {@code null}）
 * @param storageSourceName       所属存储源展示名称（目录节点为 {@code null}）
 * @param storageSourceType       所属存储源类型（目录节点为 {@code null}）
 * @param storageHealthStatus     所属存储源健康状态（目录节点为 {@code null}）
 * @param childCount              目录随同回收的后代节点总数（文件为 {@code 0}）
 * @param fileCount               统计范围内的文件数量
 * @param totalSize               统计范围内的总字节数
 * @param createdAt               节点创建时间
 * @param updatedAt               节点最后更新时间
 */
public record RecycleItemResponse(
    Long id,
    VirtualNodeType nodeType,
    String name,
    String logicalPath,
    Long originalParentId,
    Boolean originalParentAvailable,
    Instant deletedAt,
    Long fileSize,
    String mimeType,
    Long storageSourceId,
    String storageSourceName,
    StorageType storageSourceType,
    HealthStatus storageHealthStatus,
    int childCount,
    int fileCount,
    long totalSize,
    Instant createdAt,
    Instant updatedAt
) {

    /**
     * 从联表聚合投影构建脱敏响应对象
     *
     * @param projection 回收站顶层节点投影
     * @return 回收站条目响应对象
     */
    public static RecycleItemResponse from(RecycledNodeProjection projection) {
        Objects.requireNonNull(projection, "projection must not be null");
        return new RecycleItemResponse(
            projection.getId(),
            projection.getNodeType(),
            projection.getName(),
            projection.getLogicalPath(),
            projection.getOriginalParentId(),
            Boolean.TRUE.equals(projection.getOriginalParentAvailable()),
            projection.getDeletedAt(),
            projection.getFileSize(),
            projection.getMimeType(),
            projection.getStorageSourceId(),
            projection.getStorageSourceName(),
            projection.getStorageSourceType(),
            projection.getStorageHealthStatus(),
            projection.getChildCount() != null ? projection.getChildCount() : 0,
            projection.getFileCount() != null ? projection.getFileCount() : 0,
            projection.getTotalSize() != null ? projection.getTotalSize() : 0L,
            projection.getCreatedAt(),
            projection.getUpdatedAt()
        );
    }
}
