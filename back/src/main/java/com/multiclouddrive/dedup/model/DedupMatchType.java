package com.multiclouddrive.dedup.model;

/**
 * 重复文件冗余簇匹配类型枚举，取值与数据库 {@code dedup_group.match_type} 约束一致
 */
public enum DedupMatchType {

    /**
     * 三级漏斗全量 SHA-256 精确匹配
     */
    EXACT_SHA256,

    /**
     * 文本 SimHash 近似匹配（预留扩展）
     */
    SIMHASH,

    /**
     * 图像 pHash 近似匹配（预留扩展）
     */
    PHASH
}
