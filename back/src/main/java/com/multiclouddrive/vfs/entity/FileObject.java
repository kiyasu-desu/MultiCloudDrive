package com.multiclouddrive.vfs.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.Instant;

/**
 * 物理文件实体对象，对应数据库表 {@code file_object}
 */
@Data
@TableName("file_object")
public class FileObject {

    /**
     * 物理文件对象主键 ID
     */
    @TableId(type = IdType.AUTO)
    private Long id;

    /**
     * 所属物理存储源 ID
     */
    private Long storageSourceId;

    /**
     * 存储源内唯一相对路径或对象键
     */
    private String objectKey;

    /**
     * 文件精确字节大小
     */
    private Long fileSize;

    /**
     * 查重 L2 快速预哈希（留空待查重时懒计算）
     */
    private String quickHash;

    /**
     * 全量 SHA-256 哈希（留空待查重时懒计算）
     */
    private String sha256;

    /**
     * 标准 MIME 类型
     */
    private String mimeType;

    /**
     * 指向该物理对象的逻辑文件节点引用计数
     */
    private Integer refCount;

    /**
     * 创建时间
     */
    private Instant createdAt;

    /**
     * 更新时间
     */
    private Instant updatedAt;
}
