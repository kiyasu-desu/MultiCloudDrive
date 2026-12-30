package com.multiclouddrive.dashboard.dto;

import com.multiclouddrive.dashboard.model.FileCategory;

import java.util.List;

/**
 * 多云全景监控看板文件类型分布脱敏响应
 *
 * @param storageSourceId   可选筛选的存储源 ID（全平台统计时为 {@code null}）
 * @param storageSourceName 可选筛选的存储源名称（全平台统计时为 {@code null}）
 * @param totalFiles        活跃可达文件总数
 * @param totalBytes        活跃可达文件总字节数
 * @param categories        7 大语义分类统计列表（按枚举固定顺序返回，含零值分类）
 * @param topExtensions     按占用空间降序、文件数降序、扩展名升序排列的 Top 8 扩展名统计
 */
public record DashboardTypeDistributionResponse(
    Long storageSourceId,
    String storageSourceName,
    long totalFiles,
    long totalBytes,
    List<CategoryStat> categories,
    List<ExtensionStat> topExtensions
) {

    /**
     * 单个文件语义分类统计
     *
     * @param category     语义分类枚举
     * @param label        分类中文标签
     * @param fileCount    文件数量
     * @param totalBytes   文件总字节数
     * @param countPercent 按文件数量的占比（百分比，保留 1 位小数，总量为 0 时为 0.0）
     * @param sizePercent  按占用空间的占比（百分比，保留 1 位小数，总量为 0 时为 0.0）
     */
    public record CategoryStat(
        FileCategory category,
        String label,
        long fileCount,
        long totalBytes,
        double countPercent,
        double sizePercent
    ) {
    }

    /**
     * 扩展名维度统计明细
     *
     * @param extension    小写扩展名（不含前导点，无扩展名为空字符串）
     * @param fileCount    文件数量
     * @param totalBytes   文件总字节数
     * @param countPercent 按文件数量的占比（百分比，保留 1 位小数，总量为 0 时为 0.0）
     * @param sizePercent  按占用空间的占比（百分比，保留 1 位小数，总量为 0 时为 0.0）
     */
    public record ExtensionStat(
        String extension,
        long fileCount,
        long totalBytes,
        double countPercent,
        double sizePercent
    ) {
    }
}
