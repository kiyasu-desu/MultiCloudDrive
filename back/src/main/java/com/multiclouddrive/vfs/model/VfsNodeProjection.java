package com.multiclouddrive.vfs.model;

import com.multiclouddrive.storage.model.HealthStatus;
import com.multiclouddrive.storage.model.StorageType;
import lombok.Data;

import java.time.Instant;

/**
 * 虚拟节点关联物理文件对象与存储源脱敏元信息的联表查询投影
 */
@Data
public class VfsNodeProjection {

    /**
     * 虚拟节点主键 ID
     */
    private Long id;

    /**
     * 父节点 ID（{@code 0} 表示逻辑根目录）
     */
    private Long parentId;

    /**
     * 节点类型（{@code DIR} / {@code FILE}）
     */
    private VirtualNodeType nodeType;

    /**
     * 节点名称
     */
    private String name;

    /**
     * 完整逻辑虚拟路径
     */
    private String logicalPath;

    /**
     * 关联物理文件对象 ID（目录节点为 {@code null}）
     */
    private Long fileObjectId;

    /**
     * 节点生命周期状态
     */
    private VirtualNodeStatus status;

    /**
     * 创建时间
     */
    private Instant createdAt;

    /**
     * 更新时间
     */
    private Instant updatedAt;

    /**
     * 文件字节大小（目录节点为 {@code null}）
     */
    private Long fileSize;

    /**
     * 标准 MIME 类型（目录节点为 {@code null}）
     */
    private String mimeType;

    /**
     * 所属物理存储源 ID（目录节点为 {@code null}）
     */
    private Long storageSourceId;

    /**
     * 所属物理存储源展示名称（目录节点为 {@code null}）
     */
    private String storageSourceName;

    /**
     * 所属物理存储源类型（目录节点为 {@code null}）
     */
    private StorageType storageSourceType;

    /**
     * 所属物理存储源当前健康状态（目录节点为 {@code null}）
     */
    private HealthStatus storageHealthStatus;
}
