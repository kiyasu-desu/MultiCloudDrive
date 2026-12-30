package com.multiclouddrive.dedup.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.multiclouddrive.dedup.model.DedupTaskStatus;
import lombok.Data;

import java.time.Instant;

/**
 * 跨源三级漏斗查重任务实体，对应数据库表 {@code dedup_task}
 */
@Data
@TableName("dedup_task")
public class DedupTask {

    /**
     * 查重任务主键 ID
     */
    @TableId(type = IdType.AUTO)
    private Long id;

    /**
     * 限定的存储源 ID（为 {@code null} 表示全库跨源扫描）
     */
    private Long scopeSourceId;

    /**
     * 查重任务执行状态
     */
    private DedupTaskStatus status;

    /**
     * 本次纳入扫描的活跃文件总数
     */
    private Integer scannedFiles;

    /**
     * L1 文件大小初筛后进入 L2 的候选文件数
     */
    @TableField("l1_candidates")
    private Integer l1Candidates;

    /**
     * L2 快速预哈希筛选后进入 L3 的候选文件数
     */
    @TableField("l2_candidates")
    private Integer l2Candidates;

    /**
     * L3 精确核验命中的重复文件冗余簇数量
     */
    private Integer duplicateGroups;

    /**
     * 按物理对象去重核算的预计可释放空间（字节）
     */
    private Long reclaimableBytes;

    /**
     * 失败原因或部分跳过文件的脱敏告警摘要
     */
    private String errorMessage;

    /**
     * 任务开始时间
     */
    private Instant startedAt;

    /**
     * 任务结束时间（运行中为 {@code null}）
     */
    private Instant finishedAt;
}
