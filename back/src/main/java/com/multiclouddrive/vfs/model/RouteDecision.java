package com.multiclouddrive.vfs.model;

import com.multiclouddrive.source.entity.StorageSource;

import java.util.Objects;

/**
 * 智能写入路由决策结果，携带选中的目标存储源与评分快照信息
 *
 * @param storageSource      被选中的目标存储源实体
 * @param routeScore         综合路由评分（范围 {@code [0.0, 1.0]}，保留 6 位小数）
 * @param capacityRatio      参与评分的剩余容量比例（范围 {@code [0.0, 1.0]}）
 * @param effectiveLatencyMs 参与评分的有效延迟（毫秒）
 * @param autoSelected       是否由智能路由自动选出（{@code false} 表示用户显式指定）
 * @param candidateCount     通过准入与容量校验的候选存储源数量（显式指定时为 {@code 1}）
 */
public record RouteDecision(
    StorageSource storageSource,
    double routeScore,
    double capacityRatio,
    int effectiveLatencyMs,
    Boolean autoSelected,
    int candidateCount
) {

    /**
     * 紧凑构造器，校验核心字段非空
     */
    public RouteDecision {
        Objects.requireNonNull(storageSource, "storageSource must not be null");
        Objects.requireNonNull(autoSelected, "autoSelected must not be null");
    }
}
