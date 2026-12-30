package com.multiclouddrive.dedup.model;

import com.multiclouddrive.storage.model.HealthStatus;
import lombok.Data;
import lombok.ToString;

import java.time.Instant;

/**
 * 三级漏斗查重扫描候选文件投影（屏蔽 {@code objectKey} 避免日志意外泄露）
 */
@Data
@ToString(exclude = "objectKey")
public class DedupScanCandidate {

    /**
     * 虚拟文件节点主键 ID
     */
    private Long virtualNodeId;

    /**
     * 虚拟文件完整逻辑路径
     */
    private String logicalPath;

    /**
     * 虚拟节点创建时间
     */
    private Instant createdAt;

    /**
     * 关联物理文件对象主键 ID
     */
    private Long fileObjectId;

    /**
     * 所属存储源主键 ID
     */
    private Long storageSourceId;

    /**
     * 存储源内物理对象键（严禁写入日志或响应）
     */
    private String objectKey;

    /**
     * 单文件精确字节大小
     */
    private Long fileSize;

    /**
     * 数据库已缓存的 L2 快速预哈希
     */
    private String quickHash;

    /**
     * 数据库已缓存的 L3 全量 SHA-256 哈希
     */
    private String sha256;

    /**
     * 所属存储源健康状态
     */
    private HealthStatus storageHealthStatus;

    /**
     * 所属存储源优先级权重
     */
    private Integer storagePriorityWeight;
}
