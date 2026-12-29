package com.multiclouddrive.snapshot.service;

import com.multiclouddrive.snapshot.dto.SnapshotBatchDetailResponse;
import com.multiclouddrive.snapshot.dto.SnapshotBatchPageResponse;
import com.multiclouddrive.snapshot.model.OperationType;
import com.multiclouddrive.snapshot.model.SnapshotStatus;

/**
 * 操作快照批次查询、逐节点对照与可回滚预判服务接口
 */
public interface OperationSnapshotQueryService {

    /**
     * 按批次聚合分页查询操作快照摘要列表
     *
     * @param opType   可选操作类型过滤
     * @param status   可选快照状态过滤
     * @param keyword  可选批次号/名称/路径关键词（忽略大小写包含匹配）
     * @param page     页码（从 1 开始，缺省 1）
     * @param pageSize 每页条数（1～100，缺省 20）
     * @return 分页批次摘要与可回滚预判结果
     */
    SnapshotBatchPageResponse listBatches(
        OperationType opType,
        SnapshotStatus status,
        String keyword,
        Integer page,
        Integer pageSize
    );

    /**
     * 查询指定操作快照批次详情及逐节点变更前后、当前实时状态对照
     *
     * @param batchId 操作批次 UUID
     * @return 批次详情与状态对照响应
     */
    SnapshotBatchDetailResponse getBatchDetail(String batchId);
}
