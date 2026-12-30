package com.multiclouddrive.dashboard.service.impl;

import com.multiclouddrive.common.api.ErrorCode;
import com.multiclouddrive.common.exception.BusinessException;
import com.multiclouddrive.dashboard.dto.DashboardTypeDistributionResponse;
import com.multiclouddrive.dashboard.dto.DashboardTypeDistributionResponse.CategoryStat;
import com.multiclouddrive.dashboard.dto.DashboardTypeDistributionResponse.ExtensionStat;
import com.multiclouddrive.dashboard.mapper.DashboardTypeDistributionMapper;
import com.multiclouddrive.dashboard.mapper.DashboardTypeDistributionMapper.MimeExtensionAggregateRow;
import com.multiclouddrive.dashboard.model.FileCategory;
import com.multiclouddrive.dashboard.service.DashboardTypeDistributionService;
import com.multiclouddrive.dashboard.support.FileCategoryClassifier;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** 多云全景监控看板文件类型分布聚合查询服务实现（只读 {@code REPEATABLE_READ} 快照） */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class DashboardTypeDistributionServiceImpl implements DashboardTypeDistributionService {

    /** 合法存储源主键 ID 最小值 */
    private static final long MIN_VALID_ID = 1L;
    /** 零值常量 */
    private static final long ZERO = 0L;
    /** 百分比换算系数 */
    private static final double PERCENT_FACTOR = 100.0D;
    /** 使用率下限 */
    private static final double MIN_PERCENT = 0.0D;
    /** 使用率上限 */
    private static final double MAX_PERCENT = 100.0D;
    /** 百分比保留 1 位小数时的舍入倍率 */
    private static final double PERCENT_ROUNDING_FACTOR = 10.0D;
    /** Top 扩展名最大返回数量 */
    private static final int TOP_EXTENSION_LIMIT = 8;
    /** 无扩展名场景的空扩展名标识 */
    private static final String EMPTY_EXTENSION = "";
    /** 扩展名前导点号 */
    private static final String EXTENSION_PREFIX = ".";
    /** 扩展名统计数组长度（数量与字节数） */
    private static final int STAT_ENTRY_SIZE = 2;
    /** 扩展名统计数组：数量下标 */
    private static final int STAT_FILE_COUNT_INDEX = 0;
    /** 扩展名统计数组：总字节数下标 */
    private static final int STAT_TOTAL_BYTES_INDEX = 1;
    /** 文件类型分布聚合 Mapper */
    private final DashboardTypeDistributionMapper dashboardTypeDistributionMapper;

    @Override
    public DashboardTypeDistributionResponse getTypeDistribution(Long storageSourceId) {
        if (storageSourceId != null && storageSourceId < MIN_VALID_ID) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "存储源 ID 非法");
        }
        String storageSourceName = null;
        if (storageSourceId != null) {
            storageSourceName = dashboardTypeDistributionMapper.selectSourceNameById(storageSourceId);
            if (storageSourceName == null) {
                throw new BusinessException(ErrorCode.NOT_FOUND, "存储源不存在");
            }
        }

        List<MimeExtensionAggregateRow> rows =
            dashboardTypeDistributionMapper.selectActiveFileAggregates(storageSourceId);
        FileCategory[] categories = FileCategory.values();
        long[] categoryFiles = new long[categories.length];
        long[] categoryBytes = new long[categories.length];
        Map<String, long[]> extensionStats = new HashMap<>();
        long totalFiles = ZERO;
        long totalBytes = ZERO;
        if (rows != null) {
            for (MimeExtensionAggregateRow row : rows) {
                if (row == null) {
                    continue;
                }
                long fileCount = row.getFileCount() == null ? ZERO : row.getFileCount();
                long bytes = row.getTotalBytes() == null ? ZERO : row.getTotalBytes();
                FileCategory category = FileCategoryClassifier.classifyByMimeAndExtension(
                    row.getMimeType(), row.getExtension()
                );
                categoryFiles[category.ordinal()] += fileCount;
                categoryBytes[category.ordinal()] += bytes;
                totalFiles += fileCount;
                totalBytes += bytes;
                String extension = normalizeExtension(row.getExtension());
                long[] stat = extensionStats.computeIfAbsent(extension, key -> new long[STAT_ENTRY_SIZE]);
                stat[STAT_FILE_COUNT_INDEX] += fileCount;
                stat[STAT_TOTAL_BYTES_INDEX] += bytes;
            }
        }

        List<CategoryStat> categoryStats = new ArrayList<>(categories.length);
        for (FileCategory category : categories) {
            long fileCount = categoryFiles[category.ordinal()];
            long bytes = categoryBytes[category.ordinal()];
            categoryStats.add(new CategoryStat(
                category,
                category.getLabel(),
                fileCount,
                bytes,
                computePercent(fileCount, totalFiles),
                computePercent(bytes, totalBytes)
            ));
        }
        List<ExtensionStat> topExtensions = buildTopExtensions(extensionStats, totalFiles, totalBytes);
        return new DashboardTypeDistributionResponse(
            storageSourceId, storageSourceName, totalFiles, totalBytes, List.copyOf(categoryStats), topExtensions
        );
    }

    private List<ExtensionStat> buildTopExtensions(
        Map<String, long[]> extensionStats, long totalFiles, long totalBytes
    ) {
        List<Map.Entry<String, long[]>> sorted = new ArrayList<>(extensionStats.entrySet());
        sorted.sort((left, right) -> {
            int bytesCompared = Long.compare(
                right.getValue()[STAT_TOTAL_BYTES_INDEX], left.getValue()[STAT_TOTAL_BYTES_INDEX]
            );
            if (bytesCompared != 0) {
                return bytesCompared;
            }
            int countCompared = Long.compare(
                right.getValue()[STAT_FILE_COUNT_INDEX], left.getValue()[STAT_FILE_COUNT_INDEX]
            );
            if (countCompared != 0) {
                return countCompared;
            }
            return left.getKey().compareTo(right.getKey());
        });
        int limit = Math.min(TOP_EXTENSION_LIMIT, sorted.size());
        List<ExtensionStat> result = new ArrayList<>(limit);
        for (int i = 0; i < limit; i++) {
            Map.Entry<String, long[]> entry = sorted.get(i);
            long fileCount = entry.getValue()[STAT_FILE_COUNT_INDEX];
            long bytes = entry.getValue()[STAT_TOTAL_BYTES_INDEX];
            result.add(new ExtensionStat(
                entry.getKey(), fileCount, bytes, computePercent(fileCount, totalFiles),
                computePercent(bytes, totalBytes)
            ));
        }
        return List.copyOf(result);
    }

    private double computePercent(long part, long total) {
        if (total <= ZERO) {
            return MIN_PERCENT;
        }
        double raw = ((double) part / (double) total) * PERCENT_FACTOR;
        double clamped = Math.min(MAX_PERCENT, Math.max(MIN_PERCENT, raw));
        return Math.round(clamped * PERCENT_ROUNDING_FACTOR) / PERCENT_ROUNDING_FACTOR;
    }

    private String normalizeExtension(String extension) {
        if (extension == null || extension.isBlank()) {
            return EMPTY_EXTENSION;
        }
        String normalized = extension.trim().toLowerCase(Locale.ROOT);
        return normalized.startsWith(EXTENSION_PREFIX) ? normalized.substring(EXTENSION_PREFIX.length()) : normalized;
    }

}
