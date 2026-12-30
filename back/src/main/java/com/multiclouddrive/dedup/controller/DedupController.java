package com.multiclouddrive.dedup.controller;

import com.multiclouddrive.common.api.ApiResponse;
import com.multiclouddrive.dedup.dto.DedupCleanRequest;
import com.multiclouddrive.dedup.dto.DedupCleanResponse;
import com.multiclouddrive.dedup.dto.DedupGroupPageResponse;
import com.multiclouddrive.dedup.dto.DedupScanRequest;
import com.multiclouddrive.dedup.dto.DedupTaskResponse;
import com.multiclouddrive.dedup.service.DedupCleanService;
import com.multiclouddrive.dedup.service.DedupGroupQueryService;
import com.multiclouddrive.dedup.service.DedupGroupQueryService.QueryParams;
import com.multiclouddrive.dedup.service.DedupTaskService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 跨源三级漏斗精确查重 REST 控制器
 */
@RestController
@RequestMapping("/api/v1/dedup")
@RequiredArgsConstructor
public class DedupController {

    /**
     * 查重异步任务调度与查询服务
     */
    private final DedupTaskService dedupTaskService;

    /**
     * 冗余簇分页筛选与实时状态聚合查询服务
     */
    private final DedupGroupQueryService dedupGroupQueryService;

    /**
     * 冗余副本防整组全删安全清洗服务
     */
    private final DedupCleanService dedupCleanService;

    /**
     * 触发跨源或指定存储源的三级漏斗精确查重扫描任务
     *
     * @param request 可选扫描范围参数（为空表示全库跨源扫描）
     * @return 处于 {@code RUNNING} 状态的任务响应
     */
    @PostMapping("/scan")
    public ApiResponse<DedupTaskResponse> triggerScan(
        @Valid @RequestBody(required = false) DedupScanRequest request
    ) {
        return ApiResponse.ok(dedupTaskService.triggerScan(request));
    }

    /**
     * 查询最近的查重任务列表（按开始时间与主键倒序）
     *
     * @param limit 可选返回条数上限（默认 10，合法范围 1～50）
     * @return 脱敏后的任务列表响应
     */
    @GetMapping("/tasks")
    public ApiResponse<List<DedupTaskResponse>> listRecentTasks(
        @RequestParam(required = false) Integer limit
    ) {
        return ApiResponse.ok(dedupTaskService.listRecentTasks(limit));
    }

    /**
     * 查询指定查重任务的实时执行状态与漏斗统计详情
     *
     * @param taskId 查重任务主键 ID
     * @return 脱敏后的任务详情响应
     */
    @GetMapping("/tasks/{taskId}")
    public ApiResponse<DedupTaskResponse> getTask(@PathVariable Long taskId) {
        return ApiResponse.ok(dedupTaskService.getTask(taskId));
    }

    /**
     * 分页筛选查询冗余簇列表及任务级实时汇总指标
     *
     * @param taskId          可选任务 ID（缺省自动取最新 {@code COMPLETED} 任务）
     * @param keyword         可选文件名/路径/指纹关键词
     * @param storageSourceId 可选限定包含该存储源副本的冗余簇
     * @param status          可选状态筛选（{@code ALL} / {@code PENDING} / {@code RESOLVED}）
     * @param sortBy          可选排序字段（{@code reclaimableBytes} / {@code fileSize} / {@code fileCount}）
     * @param sortOrder       可选排序方向（{@code desc} / {@code asc}）
     * @param page            可选页码（缺省 1）
     * @param pageSize        可选每页条数（缺省 10，最大 50）
     * @return 脱敏冗余簇分页响应
     */
    @GetMapping("/groups")
    public ApiResponse<DedupGroupPageResponse> listGroups(
        @RequestParam(required = false) Long taskId,
        @RequestParam(required = false) String keyword,
        @RequestParam(required = false) Long storageSourceId,
        @RequestParam(required = false) String status,
        @RequestParam(required = false) String sortBy,
        @RequestParam(required = false) String sortOrder,
        @RequestParam(required = false) Integer page,
        @RequestParam(required = false) Integer pageSize
    ) {
        return ApiResponse.ok(dedupGroupQueryService.listGroups(
            new QueryParams(taskId, keyword, storageSourceId, status, sortBy, sortOrder, page, pageSize)
        ));
    }

    /**
     * 批量安全清洗选中的冗余副本（移入虚拟回收站并写入 {@code DEDUP_CLEAN} 操作快照）
     *
     * @param request 待清理成员 ID 列表（1～200 项，须属同一查重任务）
     * @return 含快照批次号、清理数量与预计释放字节数的脱敏响应
     */
    @PostMapping("/clean")
    public ApiResponse<DedupCleanResponse> cleanItems(@Valid @RequestBody DedupCleanRequest request) {
        return ApiResponse.ok(dedupCleanService.cleanItems(request));
    }
}
