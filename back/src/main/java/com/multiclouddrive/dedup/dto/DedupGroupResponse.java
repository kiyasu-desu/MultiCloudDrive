package com.multiclouddrive.dedup.dto;

import com.multiclouddrive.dedup.model.DedupMatchType;

import java.util.List;

/**
 * 单个重复文件冗余簇及内联副本列表响应对象
 *
 * @param id                        冗余簇主键 ID
 * @param taskId                    所属查重任务 ID
 * @param matchType                 匹配维度类型
 * @param fingerprint               簇特征指纹
 * @param fileSize                  单文件字节大小
 * @param fileCount                 扫描时记录的初始副本总数
 * @param activeFileCount           当前实时 {@code ACTIVE} 副本数量
 * @param reclaimableBytes          扫描时记录的初始可释放字节数
 * @param remainingReclaimableBytes 当前按活跃物理对象去重核算的剩余可释放字节数
 * @param groupStatus               派生簇状态（{@code PENDING} / {@code RESOLVED}）
 * @param items                     按推荐保留与逻辑路径排序的副本明细列表
 */
public record DedupGroupResponse(
    Long id,
    Long taskId,
    DedupMatchType matchType,
    String fingerprint,
    Long fileSize,
    Integer fileCount,
    Integer activeFileCount,
    Long reclaimableBytes,
    Long remainingReclaimableBytes,
    String groupStatus,
    List<DedupGroupItemResponse> items
) {
}
