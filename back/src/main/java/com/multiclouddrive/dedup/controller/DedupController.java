package com.multiclouddrive.dedup.controller;

import com.multiclouddrive.common.api.ApiResponse;
import com.multiclouddrive.dedup.dto.DedupScanRequest;
import com.multiclouddrive.dedup.dto.DedupTaskResponse;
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
}
