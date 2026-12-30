package com.multiclouddrive.dedup.model;

import com.multiclouddrive.storage.model.HealthStatus;
import com.multiclouddrive.storage.model.StorageType;
import com.multiclouddrive.vfs.model.VirtualNodeStatus;
import lombok.Data;

import java.time.Instant;

/**
 * 冗余簇成员实时联表查询脱敏投影（不含 {@code encrypted_config}、{@code object_key} 与 {@code base_path}）
 */
@Data
public class DedupGroupMemberProjection {

    /**
     * 冗余簇成员明细主键 ID
     */
    private Long itemId;

    /**
     * 所属冗余簇 ID
     */
    private Long groupId;

    /**
     * 关联的虚拟文件节点 ID
     */
    private Long virtualNodeId;

    /**
     * 是否推荐作为主版本保留（映射 {@code is_recommended}）
     */
    private Boolean recommended;

    /**
     * 成员处置状态
     */
    private DedupItemActionStatus actionStatus;

    /**
     * 虚拟节点父目录 ID
     */
    private Long parentId;

    /**
     * 虚拟文件名称
     */
    private String fileName;

    /**
     * 虚拟文件完整逻辑路径
     */
    private String logicalPath;

    /**
     * 虚拟文件实时生命周期状态
     */
    private VirtualNodeStatus nodeStatus;

    /**
     * 虚拟节点创建时间
     */
    private Instant nodeCreatedAt;

    /**
     * 虚拟节点更新时间
     */
    private Instant nodeUpdatedAt;

    /**
     * 物理文件对象 ID
     */
    private Long fileObjectId;

    /**
     * 文件精确字节大小
     */
    private Long fileSize;

    /**
     * 标准 MIME 类型
     */
    private String mimeType;

    /**
     * 所属存储源 ID
     */
    private Long storageSourceId;

    /**
     * 所属存储源显示名称
     */
    private String storageSourceName;

    /**
     * 所属存储源类型
     */
    private StorageType storageSourceType;

    /**
     * 所属存储源当前健康状态
     */
    private HealthStatus storageHealthStatus;

    /**
     * 所属存储源优先级权重
     */
    private Integer storagePriorityWeight;
}
