package com.multiclouddrive.dedup.dto;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.List;

/**
 * 批量安全清洗冗余副本请求参数
 *
 * @param itemIds 待移入虚拟回收站的冗余簇成员 ID 列表（1～200 项，须属同一查重任务）
 */
public record DedupCleanRequest(
    @NotEmpty(message = "待清理项列表不能为空")
    @Size(max = MAX_BATCH_CLEAN_SIZE, message = "单次批量清理项数不能超过 200")
    List<@NotNull(message = "清理项 ID 不能为空") @Min(value = MIN_ITEM_ID, message = "清理项 ID 必须大于或等于 1") Long> itemIds
) {

    /**
     * 单次批量清理最大成员数量
     */
    public static final int MAX_BATCH_CLEAN_SIZE = 200;

    /**
     * 合法成员主键 ID 最小值
     */
    private static final long MIN_ITEM_ID = 1L;
}
