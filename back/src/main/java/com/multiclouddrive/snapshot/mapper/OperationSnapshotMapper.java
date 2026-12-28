package com.multiclouddrive.snapshot.mapper;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.multiclouddrive.snapshot.entity.OperationSnapshot;
import org.apache.ibatis.annotations.Mapper;

import java.util.List;

/**
 * 操作快照事务表 {@code operation_snapshot} Mapper 接口
 */
@Mapper
public interface OperationSnapshotMapper extends BaseMapper<OperationSnapshot> {

    /**
     * 按批次号查询操作快照记录（经由 MyBatis-Plus 激活 JSONB {@code TypeHandler} 自动结果映射）
     *
     * @param batchId 操作批次 UUID
     * @return 按主键升序排列的快照记录列表；批次号为空白时返回空列表
     */
    default List<OperationSnapshot> selectByBatchId(String batchId) {
        if (batchId == null || batchId.isBlank()) {
            return List.of();
        }
        return selectList(new LambdaQueryWrapper<OperationSnapshot>()
            .eq(OperationSnapshot::getBatchId, batchId)
            .orderByAsc(OperationSnapshot::getId));
    }

    /**
     * 按目标虚拟节点 ID 查询历史操作快照记录（按时间倒序）
     *
     * @param targetNodeId 目标虚拟节点主键 ID
     * @return 按创建时间与主键倒序排列的快照记录列表；节点 ID 为空时返回空列表
     */
    default List<OperationSnapshot> selectByTargetNodeId(Long targetNodeId) {
        if (targetNodeId == null) {
            return List.of();
        }
        return selectList(new LambdaQueryWrapper<OperationSnapshot>()
            .eq(OperationSnapshot::getTargetNodeId, targetNodeId)
            .orderByDesc(OperationSnapshot::getCreatedAt)
            .orderByDesc(OperationSnapshot::getId));
    }
}
