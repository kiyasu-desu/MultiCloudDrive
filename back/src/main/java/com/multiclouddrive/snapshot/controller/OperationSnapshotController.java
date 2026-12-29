package com.multiclouddrive.snapshot.controller;

import com.multiclouddrive.common.api.ApiResponse;
import com.multiclouddrive.snapshot.dto.SnapshotBatchDetailResponse;
import com.multiclouddrive.snapshot.dto.SnapshotBatchPageResponse;
import com.multiclouddrive.snapshot.dto.SnapshotRollbackResponse;
import com.multiclouddrive.snapshot.model.OperationType;
import com.multiclouddrive.snapshot.model.SnapshotStatus;
import com.multiclouddrive.snapshot.service.OperationSnapshotQueryService;
import com.multiclouddrive.snapshot.service.OperationSnapshotRollbackService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 操作快照查询与状态对照 REST 控制器
 */
@RestController
@RequestMapping("/api/v1/snapshots")
@RequiredArgsConstructor
public class OperationSnapshotController {

    /**
     * 操作快照查询服务
     */
    private final OperationSnapshotQueryService snapshotQueryService;

    /**
     * 操作快照一键回滚服务
     */
    private final OperationSnapshotRollbackService snapshotRollbackService;

    /**
     * 分页筛选查询操作快照批次摘要及可回滚预判状态
     *
     * @param opType   可选操作类型过滤
     * @param status   可选快照状态过滤
     * @param keyword  可选批次号/名称/路径关键词
     * @param page     页码（从 1 开始，缺省 1）
     * @param pageSize 每页条数（1～100，缺省 20）
     * @return 分页批次摘要列表
     */
    @GetMapping
    public ApiResponse<SnapshotBatchPageResponse> listBatches(
        @RequestParam(required = false) OperationType opType,
        @RequestParam(required = false) SnapshotStatus status,
        @RequestParam(required = false) String keyword,
        @RequestParam(required = false) Integer page,
        @RequestParam(required = false) Integer pageSize
    ) {
        return ApiResponse.ok(snapshotQueryService.listBatches(opType, status, keyword, page, pageSize));
    }

    /**
     * 查询指定操作快照批次详情及逐节点变更前后、当前实时状态对照
     *
     * @param batchId 操作批次 UUID
     * @return 批次详情与状态对照响应
     */
    @GetMapping("/{batchId}")
    public ApiResponse<SnapshotBatchDetailResponse> getBatchDetail(@PathVariable String batchId) {
        return ApiResponse.ok(snapshotQueryService.getBatchDetail(batchId));
    }

    /**
     * 按批次号一键原子回滚操作快照（当前支持 {@code RENAME} 与 {@code MOVE}）
     *
     * @param batchId 操作批次 UUID
     * @return 回滚统计与完成时间响应
     */
    @PostMapping("/{batchId}/rollback")
    public ApiResponse<SnapshotRollbackResponse> rollbackBatch(@PathVariable String batchId) {
        return ApiResponse.ok(snapshotRollbackService.rollbackBatch(batchId));
    }
}
