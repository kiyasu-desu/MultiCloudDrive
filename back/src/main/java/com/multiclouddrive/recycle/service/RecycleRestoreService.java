package com.multiclouddrive.recycle.service;

import com.multiclouddrive.recycle.dto.RecycleRestoreRequest;
import com.multiclouddrive.recycle.dto.RecycleRestoreResponse;

import java.util.List;

/**
 * 虚拟回收站批量还原服务接口
 */
public interface RecycleRestoreService {

    /**
     * 批量还原一个或多个顶层 {@code RECYCLED} 虚拟节点，级联重算后代逻辑路径并写入 {@code RESTORE} 操作快照
     *
     * @param request 批量还原请求参数
     * @return 还原批次统计及顶层落地明细
     */
    RecycleRestoreResponse restore(RecycleRestoreRequest request);

    /**
     * 回收站批量还原同事务领域事件（仅包含本次恢复为 {@code ACTIVE} 的文件型节点 ID）
     *
     * @param restoredFileNodeIds 本次还原的文件型虚拟节点主键 ID 列表
     */
    record NodesRestoredEvent(List<Long> restoredFileNodeIds) {
    }
}
