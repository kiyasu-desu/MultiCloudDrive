package com.multiclouddrive.dedup.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.multiclouddrive.dedup.model.DedupItemActionStatus;
import lombok.Data;

/**
 * 冗余簇关联虚拟文件成员明细实体，对应数据库表 {@code dedup_group_item}
 */
@Data
@TableName("dedup_group_item")
public class DedupGroupItem {

    /**
     * 成员明细主键 ID
     */
    @TableId(type = IdType.AUTO)
    private Long id;

    /**
     * 所属冗余簇 ID
     */
    private Long groupId;

    /**
     * 关联的虚拟文件节点 ID
     */
    private Long virtualNodeId;

    /**
     * 是否推荐作为主版本保留（映射数据库列 {@code is_recommended}）
     */
    @TableField("is_recommended")
    private Boolean recommended;

    /**
     * 成员处置状态
     */
    private DedupItemActionStatus actionStatus;
}
