package com.multiclouddrive.recycle.service;

import com.multiclouddrive.recycle.dto.RecycleSoftDeleteRequest;
import com.multiclouddrive.recycle.dto.RecycleSoftDeleteResponse;
import com.multiclouddrive.snapshot.model.OperationType;

import java.util.List;

/**
 * 虚拟回收站批量软删除服务接口，同时预留查重冗余清理复用入口
 */
public interface RecycleSoftDeleteService {

    /**
     * 批量软删除一个或多个 {@code ACTIVE} 虚拟节点，写入 {@code SOFT_DELETE} 操作快照
     *
     * @param request 批量软删除请求参数
     * @return 软删除批次统计结果
     */
    RecycleSoftDeleteResponse softDelete(RecycleSoftDeleteRequest request);

    /**
     * 按指定操作类型批量软删除 {@code ACTIVE} 虚拟节点，仅允许 {@code SOFT_DELETE} 或 {@code DEDUP_CLEAN}
     *
     * @param nodeIds       待软删除的虚拟节点主键 ID 列表（1～200 项）
     * @param operationType 快照操作类型
     * @return 软删除批次统计结果
     */
    RecycleSoftDeleteResponse softDeleteNodes(List<Long> nodeIds, OperationType operationType);
}
