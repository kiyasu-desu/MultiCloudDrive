package com.multiclouddrive.dashboard.service;

import com.multiclouddrive.dashboard.dto.DashboardTypeDistributionResponse;

/** 多云全景监控看板文件类型分布聚合查询服务 */
public interface DashboardTypeDistributionService {

    /**
     * 统计全平台或指定存储源下活跃可达文件的 7 大语义分类分布与 Top 8 扩展名明细
     *
     * @param storageSourceId 可选限定的存储源 ID（为空表示全平台）
     * @return 文件类型分布脱敏响应
     * @throws com.multiclouddrive.common.exception.BusinessException 存储源 ID 非法（400）或指定存储源不存在（404）时抛出
     */
    DashboardTypeDistributionResponse getTypeDistribution(Long storageSourceId);
}
