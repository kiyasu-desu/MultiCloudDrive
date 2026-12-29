package com.multiclouddrive.snapshot.service;

import com.multiclouddrive.snapshot.dto.SnapshotRollbackResponse;

/**
 * 操作快照批次一键事务回滚服务接口
 */
public interface OperationSnapshotRollbackService {

    /**
     * 按批次号执行原子一致性校验与事务回滚
     *
     * @param batchId 操作批次 UUID
     * @return 回滚统计与完成时间响应
     */
    SnapshotRollbackResponse rollbackBatch(String batchId);
}
