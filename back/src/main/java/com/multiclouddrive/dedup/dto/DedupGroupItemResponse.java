package com.multiclouddrive.dedup.dto;

import com.multiclouddrive.dedup.model.DedupGroupMemberProjection;
import com.multiclouddrive.dedup.model.DedupItemActionStatus;
import com.multiclouddrive.storage.model.HealthStatus;
import com.multiclouddrive.storage.model.StorageType;
import com.multiclouddrive.vfs.model.VirtualNodeStatus;

import java.time.Instant;

/**
 * 冗余簇内单个副本成员脱敏响应对象（可直接映射预览弹窗）
 *
 * @param itemId              成员明细主键 ID
 * @param groupId             所属冗余簇 ID
 * @param virtualNodeId       关联虚拟文件节点 ID
 * @param parentId            父目录节点 ID
 * @param fileName            虚拟文件名
 * @param logicalPath         完整逻辑路径
 * @param fileSize            文件字节大小
 * @param mimeType            标准 MIME 类型
 * @param nodeStatus          虚拟节点实时生命周期状态
 * @param storageSourceId     所属存储源 ID
 * @param storageSourceName   所属存储源显示名称
 * @param storageSourceType   所属存储源类型
 * @param storageHealthStatus 所属存储源当前健康状态
 * @param recommended         是否推荐作为主版本保留
 * @param actionStatus        成员处置状态
 * @param createdAt           虚拟节点创建时间
 * @param updatedAt           虚拟节点更新时间
 */
public record DedupGroupItemResponse(
    Long itemId,
    Long groupId,
    Long virtualNodeId,
    Long parentId,
    String fileName,
    String logicalPath,
    Long fileSize,
    String mimeType,
    VirtualNodeStatus nodeStatus,
    Long storageSourceId,
    String storageSourceName,
    StorageType storageSourceType,
    HealthStatus storageHealthStatus,
    Boolean recommended,
    DedupItemActionStatus actionStatus,
    Instant createdAt,
    Instant updatedAt
) {

    /**
     * 从实时联表投影构建脱敏成员响应对象
     *
     * @param projection 成员联表投影
     * @return 脱敏成员响应对象
     */
    public static DedupGroupItemResponse from(DedupGroupMemberProjection projection) {
        return new DedupGroupItemResponse(
            projection.getItemId(),
            projection.getGroupId(),
            projection.getVirtualNodeId(),
            projection.getParentId(),
            projection.getFileName(),
            projection.getLogicalPath(),
            projection.getFileSize(),
            projection.getMimeType(),
            projection.getNodeStatus(),
            projection.getStorageSourceId(),
            projection.getStorageSourceName(),
            projection.getStorageSourceType(),
            projection.getStorageHealthStatus(),
            Boolean.TRUE.equals(projection.getRecommended()),
            projection.getActionStatus(),
            projection.getNodeCreatedAt(),
            projection.getNodeUpdatedAt()
        );
    }
}
