package com.multiclouddrive.dedup.dto;

import jakarta.validation.constraints.Min;

/**
 * 发起跨源精确查重扫描请求参数
 *
 * @param scopeSourceId 可选限定的存储源 ID（为空表示全库跨源扫描）
 */
public record DedupScanRequest(
    @Min(value = MIN_SCOPE_SOURCE_ID, message = "存储源 ID 必须大于或等于 1")
    Long scopeSourceId
) {

    /**
     * 合法存储源 ID 最小值
     */
    private static final long MIN_SCOPE_SOURCE_ID = 1L;
}
