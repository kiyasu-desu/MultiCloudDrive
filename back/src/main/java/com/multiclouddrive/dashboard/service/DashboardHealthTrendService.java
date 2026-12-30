package com.multiclouddrive.dashboard.service;

import com.multiclouddrive.dashboard.dto.DashboardHealthTrendResponse;

/** 多云全景监控看板存储源健康状态与响应延迟趋势聚合查询服务 */
public interface DashboardHealthTrendService {

    /**
     * 查询指定时间窗口内各存储源全窗口健康摘要与限流采样点序列
     *
     * @param window          时间窗口编码（缺省 24h，允许 1h/6h/24h/7d/30d）
     * @param storageSourceId 可选限定的存储源 ID
     * @param limitPerSource  每个存储源最大最新采样点数（缺省 60，范围 1～200）
     * @return 健康状态与延迟趋势脱敏响应
     * @throws com.multiclouddrive.common.exception.BusinessException 时间窗口、存储源 ID 或采样点数上限非法（400），或指定存储源不存在（404）时抛出
     */
    DashboardHealthTrendResponse getHealthTrend(String window, Long storageSourceId, Integer limitPerSource);
}
