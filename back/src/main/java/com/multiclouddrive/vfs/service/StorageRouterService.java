package com.multiclouddrive.vfs.service;

import com.multiclouddrive.source.entity.StorageSource;
import com.multiclouddrive.vfs.model.RouteDecision;

/**
 * 异构存储源智能写入路由服务接口
 */
public interface StorageRouterService {

    /**
     * 根据待上传文件大小及可选的显式存储源 ID 选择目标写入存储源
     *
     * <p>未显式指定存储源时，严格从处于 {@code ONLINE} 状态且可用容量满足要求的节点中，
     * 按综合路由评分择优选择；显式指定时允许 {@code ONLINE} 与 {@code DEGRADED} 状态节点，
     * 拒绝 {@code OFFLINE}、{@code DISABLED} 与 {@code UNVERIFIED} 状态节点。
     *
     * @param fileSize                 待上传文件字节大小（允许为 {@code 0}）
     * @param requestedStorageSourceId 用户显式指定的存储源 ID；为空时启用智能自动路由
     * @return 包含目标存储源与评分详情的路由决策结果
     * @throws com.multiclouddrive.common.exception.BusinessException 参数非法、存储源不存在、无可用节点或容量不足时抛出
     */
    RouteDecision selectTargetSource(long fileSize, Long requestedStorageSourceId);

    /**
     * 计算指定存储源当前的综合写入路由评分（范围 {@code [0.0, 1.0]}）
     *
     * @param source 待评分的存储源实体
     * @return 综合路由评分（保留 6 位小数）
     */
    double calculateRouteScore(StorageSource source);
}
