package com.multiclouddrive.dedup.service;

import com.multiclouddrive.dedup.dto.DedupGroupPageResponse;

/**
 * 重复文件冗余簇筛选、排序、分页与实时状态聚合查询服务
 */
public interface DedupGroupQueryService {

    /**
     * 两段式分页查询冗余簇列表及任务级实时汇总指标
     *
     * @param params 筛选、排序与分页参数（不可为 {@code null}）
     * @return 脱敏分页响应（无历史已完成任务时返回安全空分页）
     */
    DedupGroupPageResponse listGroups(QueryParams params);

    /**
     * 冗余簇分页查询参数
     *
     * @param taskId          可选任务 ID（为空时自动取最新 {@code COMPLETED} 任务）
     * @param keyword         可选文件名/路径/指纹模糊关键词
     * @param storageSourceId 可选限定包含该存储源副本的冗余簇
     * @param status          可选状态筛选（{@code ALL} / {@code PENDING} / {@code RESOLVED}）
     * @param sortBy          可选排序字段（{@code reclaimableBytes} / {@code fileSize} / {@code fileCount}）
     * @param sortOrder       可选排序方向（{@code desc} / {@code asc}）
     * @param page            可选页码（缺省 1）
     * @param pageSize        可选每页条数（缺省 10，最大 50）
     */
    record QueryParams(
        Long taskId,
        String keyword,
        Long storageSourceId,
        String status,
        String sortBy,
        String sortOrder,
        Integer page,
        Integer pageSize
    ) {
    }
}
