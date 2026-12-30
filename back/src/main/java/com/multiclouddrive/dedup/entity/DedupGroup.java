package com.multiclouddrive.dedup.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.multiclouddrive.dedup.model.DedupMatchType;
import lombok.Data;

/**
 * 重复文件冗余簇实体，对应数据库表 {@code dedup_group}
 */
@Data
@TableName("dedup_group")
public class DedupGroup {

    /**
     * 冗余簇主键 ID
     */
    @TableId(type = IdType.AUTO)
    private Long id;

    /**
     * 所属查重任务 ID
     */
    private Long taskId;

    /**
     * 冗余匹配维度类型
     */
    private DedupMatchType matchType;

    /**
     * 簇特征指纹（精确查重时为 64 位小写十六进制 SHA-256）
     */
    private String fingerprint;

    /**
     * 单文件精确字节大小
     */
    private Long fileSize;

    /**
     * 簇内包含的虚拟文件副本数量（至少为 2）
     */
    private Integer fileCount;

    /**
     * 按去重物理对象核算的预计可释放空间（字节）
     */
    private Long reclaimableBytes;
}
