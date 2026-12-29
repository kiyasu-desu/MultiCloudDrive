package com.multiclouddrive.recycle.model;

import com.multiclouddrive.storage.model.HealthStatus;
import com.multiclouddrive.storage.model.StorageType;
import com.multiclouddrive.vfs.model.VirtualNodeStatus;
import com.multiclouddrive.vfs.model.VirtualNodeType;
import lombok.Data;

import java.time.Instant;

/**
 * 虚拟回收站顶层条目聚合查询投影（含子树统计、原父目录可用状态与脱敏存储源摘要）
 */
@Data
public class RecycledNodeProjection {

    /**
     * 虚拟节点主键 ID
     */
    private Long id;

    /**
     * 当前父节点 ID（回收站顶层条目固定为 {@code 0}）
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
     * 删除前的完整逻辑虚拟路径
     */
    private String logicalPath;

    /**
     * 关联物理文件对象 ID（目录节点为 {@code null}）
     */
    private Long fileObjectId;

    /**
     * 节点生命周期状态（固定为 {@code RECYCLED}）
     */
    private VirtualNodeStatus status;

    /**
     * 软删除前的原父目录 ID
     */
    private Long originalParentId;

    /**
     * 原父目录当前是否仍处于可达的 {@code ACTIVE} 状态（原父目录为根目录时为 {@code true}）
     */
    private Boolean originalParentAvailable;

    /**
     * 移入虚拟回收站的时间
     */
    private Instant deletedAt;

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

    /**
     * 目录内随同回收的后代节点总数（不含自身；文件节点为 {@code 0}）
     */
    private Integer childCount;

    /**
     * 统计范围内的文件数量（目录为子树文件数，文件节点为 {@code 1}）
     */
    private Integer fileCount;

    /**
     * 统计范围内的总字节大小（目录为子树文件大小之和，文件节点为自身大小）
     */
    private Long totalSize;
}
