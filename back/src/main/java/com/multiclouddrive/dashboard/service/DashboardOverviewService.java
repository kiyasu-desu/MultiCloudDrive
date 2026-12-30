package com.multiclouddrive.dashboard.service;

import com.multiclouddrive.dashboard.dto.DashboardOverviewResponse;

/** 多云全景监控总览聚合查询服务 */
public interface DashboardOverviewService {
    /**
     * 汇总全部存储源的脱敏容量水位、五态健康计数、VFS 与回收站统计及去重治理收益
     *
     * @return 全景监控总览脱敏响应
     */
    DashboardOverviewResponse getOverview();
}
