package com.multiclouddrive.dashboard.controller;

import com.multiclouddrive.common.api.ApiResponse;
import com.multiclouddrive.dashboard.dto.DashboardOverviewResponse;
import com.multiclouddrive.dashboard.dto.DashboardTypeDistributionResponse;
import com.multiclouddrive.dashboard.service.DashboardOverviewService;
import com.multiclouddrive.dashboard.service.DashboardTypeDistributionService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 多云全景监控看板只读 REST 控制器 */
@RestController
@RequestMapping("/api/v1/dashboard")
@RequiredArgsConstructor
public class DashboardController {

    /** 全景总览聚合查询服务 */
    private final DashboardOverviewService dashboardOverviewService;

    /** 文件类型分布聚合查询服务 */
    private final DashboardTypeDistributionService dashboardTypeDistributionService;

    /**
     * 查询多云全景监控总览指标（容量水位、五态健康计数、VFS/回收站与去重收益）
     *
     * @return 脱敏后的全景总览响应
     */
    @GetMapping("/overview")
    public ApiResponse<DashboardOverviewResponse> getOverview() {
        return ApiResponse.ok(dashboardOverviewService.getOverview());
    }

    /**
     * 查询全平台或指定存储源的文件类型 7 大语义分类分布与 Top 8 扩展名明细
     *
     * @param storageSourceId 可选限定的存储源 ID（缺省表示全平台统计）
     * @return 脱敏后的文件类型分布响应
     */
    @GetMapping("/type-distribution")
    public ApiResponse<DashboardTypeDistributionResponse> getTypeDistribution(
        @RequestParam(required = false) Long storageSourceId
    ) {
        return ApiResponse.ok(dashboardTypeDistributionService.getTypeDistribution(storageSourceId));
    }
}
