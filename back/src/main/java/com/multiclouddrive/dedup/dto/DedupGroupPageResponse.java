package com.multiclouddrive.dedup.dto;

import java.util.List;

/**
 * 冗余簇分页列表与任务级实时汇总响应对象
 *
 * @param task     目标查重任务摘要（无历史已完成任务时为 {@code null}）
 * @param summary  任务级冗余簇实时汇总统计
 * @param page     当前页码（从 1 开始）
 * @param pageSize 每页条数
 * @param total    命中当前筛选条件的冗余簇总数
 * @param items    当前页冗余簇明细列表
 */
public record DedupGroupPageResponse(
    DedupTaskResponse task,
    TaskGroupSummary summary,
    int page,
    int pageSize,
    long total,
    List<DedupGroupResponse> items
) {

    /**
     * 构造无历史已完成任务时的安全空分页响应
     *
     * @param page     当前页码
     * @param pageSize 每页条数
     * @return 空分页响应
     */
    public static DedupGroupPageResponse empty(int page, int pageSize) {
        return new DedupGroupPageResponse(null, TaskGroupSummary.empty(), page, pageSize, 0L, List.of());
    }

    /**
     * 任务级冗余簇实时汇总指标
     *
     * @param totalGroups               冗余簇总数
     * @param pendingGroups             待处理冗余簇数（活跃副本 ≥ 2）
     * @param resolvedGroups            已解决冗余簇数（活跃副本 ≤ 1）
     * @param initialReclaimableBytes   初始可释放字节数
     * @param remainingReclaimableBytes 实时剩余可释放字节数
     */
    public record TaskGroupSummary(
        int totalGroups,
        int pendingGroups,
        int resolvedGroups,
        long initialReclaimableBytes,
        long remainingReclaimableBytes
    ) {

        /**
         * 构造全零汇总指标
         *
         * @return 全零 {@link TaskGroupSummary}
         */
        public static TaskGroupSummary empty() {
            return new TaskGroupSummary(0, 0, 0, 0L, 0L);
        }
    }
}
