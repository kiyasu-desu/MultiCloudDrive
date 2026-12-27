package com.multiclouddrive.source.dto;

import java.util.List;

/**
 * 存量物理文件扫描纳管结果报告
 *
 * @param sourceId           存储源主键 ID
 * @param scannedTotal       适配器本次列举出的条目总数
 * @param importedFiles      本轮新增纳管的物理文件数量
 * @param createdDirectories 本轮新建的逻辑目录节点数量
 * @param skippedExisting    按 {@code (storage_source_id, object_key)} 幂等跳过的已纳管文件数量
 * @param skippedConflict    因同名冲突策略跳过的条目数量
 * @param failedCount        单条处理失败的条目数量
 * @param importedBytes      本轮新增纳管的文件总字节大小
 * @param durationMs         扫描总耗时（毫秒）
 * @param warnings           截断后的告警与冲突摘要列表
 */
public record StorageScanResponse(
    Long sourceId,
    Integer scannedTotal,
    Integer importedFiles,
    Integer createdDirectories,
    Integer skippedExisting,
    Integer skippedConflict,
    Integer failedCount,
    Long importedBytes,
    Long durationMs,
    List<String> warnings
) {

    /**
     * 紧凑构造器，对告警列表执行不可变复制兜底
     */
    public StorageScanResponse {
        warnings = warnings == null ? List.of() : List.copyOf(warnings);
    }
}
