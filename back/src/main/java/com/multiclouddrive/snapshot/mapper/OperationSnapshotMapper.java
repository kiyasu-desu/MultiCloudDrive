package com.multiclouddrive.snapshot.mapper;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.multiclouddrive.snapshot.entity.OperationSnapshot;
import com.multiclouddrive.snapshot.model.NodeLatestSnapshotProjection;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.Instant;
import java.util.Collection;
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
     * 按批次号加排他行锁查询操作快照记录（经由 MyBatis-Plus 激活 JSONB {@code TypeHandler} 自动结果映射）
     *
     * @param batchId 操作批次 UUID
     * @return 按主键升序排列并已加 {@code FOR UPDATE} 锁的快照记录列表；批次号为空白时返回空列表
     */
    default List<OperationSnapshot> selectByBatchIdForUpdate(String batchId) {
        if (batchId == null || batchId.isBlank()) {
            return List.of();
        }
        return selectList(new LambdaQueryWrapper<OperationSnapshot>()
            .eq(OperationSnapshot::getBatchId, batchId)
            .orderByAsc(OperationSnapshot::getId)
            .last("FOR UPDATE"));
    }

    /**
     * 将指定批次内处于 {@code COMMITTED} 状态的快照记录原子更新为 {@code ROLLED_BACK}
     *
     * @param batchId      操作批次 UUID
     * @param rolledBackAt 回滚完成时间
     * @return 受影响行数
     */
    @Update("UPDATE operation_snapshot SET status = 'ROLLED_BACK', rolled_back_at = #{rolledBackAt} "
        + "WHERE batch_id = #{batchId} AND status = 'COMMITTED'")
    int markBatchRolledBack(@Param("batchId") String batchId, @Param("rolledBackAt") Instant rolledBackAt);

    /**
     * 按批次号集合批量查询操作快照记录（经由 MyBatis-Plus 激活 JSONB {@code TypeHandler} 自动结果映射）
     *
     * @param batchIds 操作批次 UUID 集合
     * @return 按主键升序排列的快照记录列表；集合为空时返回空列表
     */
    default List<OperationSnapshot> selectByBatchIds(Collection<String> batchIds) {
        if (batchIds == null || batchIds.isEmpty()) {
            return List.of();
        }
        return selectList(new LambdaQueryWrapper<OperationSnapshot>()
            .in(OperationSnapshot::getBatchId, batchIds)
            .orderByAsc(OperationSnapshot::getId));
    }

    /**
     * 统计满足筛选条件的操作快照批次总数
     *
     * @param opType         可选操作类型名称
     * @param status         可选快照状态名称
     * @param keywordPattern 已转义通配符并包裹 {@code %} 的大小写不敏感匹配模式
     * @return 符合条件的去重批次数
     */
    @Select("<script>"
        + "SELECT COUNT(DISTINCT batch_id) FROM operation_snapshot "
        + "<where>"
        + "<if test='opType != null'>op_type = #{opType} </if>"
        + "<if test='status != null'>AND status = #{status} </if>"
        + "<if test='keywordPattern != null'>"
        + "AND (batch_id ILIKE #{keywordPattern} ESCAPE '\\' "
        + "OR COALESCE(before_state-&gt;&gt;'name', '') ILIKE #{keywordPattern} ESCAPE '\\' "
        + "OR COALESCE(before_state-&gt;&gt;'logicalPath', '') ILIKE #{keywordPattern} ESCAPE '\\' "
        + "OR COALESCE(after_state-&gt;&gt;'name', '') ILIKE #{keywordPattern} ESCAPE '\\' "
        + "OR COALESCE(after_state-&gt;&gt;'logicalPath', '') ILIKE #{keywordPattern} ESCAPE '\\') "
        + "</if>"
        + "</where>"
        + "</script>")
    long countBatches(
        @Param("opType") String opType,
        @Param("status") String status,
        @Param("keywordPattern") String keywordPattern
    );

    /**
     * 按批次聚合时间倒序分页查询操作批次 UUID 列表
     *
     * @param opType         可选操作类型名称
     * @param status         可选快照状态名称
     * @param keywordPattern 已转义通配符并包裹 {@code %} 的大小写不敏感匹配模式
     * @param limit          单页最大条数
     * @param offset         偏移量
     * @return 按最新提交时间与主键倒序排列的批次 UUID 列表
     */
    @Select("<script>"
        + "SELECT batch_id FROM operation_snapshot "
        + "<where>"
        + "<if test='opType != null'>op_type = #{opType} </if>"
        + "<if test='status != null'>AND status = #{status} </if>"
        + "<if test='keywordPattern != null'>"
        + "AND (batch_id ILIKE #{keywordPattern} ESCAPE '\\' "
        + "OR COALESCE(before_state-&gt;&gt;'name', '') ILIKE #{keywordPattern} ESCAPE '\\' "
        + "OR COALESCE(before_state-&gt;&gt;'logicalPath', '') ILIKE #{keywordPattern} ESCAPE '\\' "
        + "OR COALESCE(after_state-&gt;&gt;'name', '') ILIKE #{keywordPattern} ESCAPE '\\' "
        + "OR COALESCE(after_state-&gt;&gt;'logicalPath', '') ILIKE #{keywordPattern} ESCAPE '\\') "
        + "</if>"
        + "</where> "
        + "GROUP BY batch_id ORDER BY MAX(created_at) DESC, MAX(id) DESC LIMIT #{limit} OFFSET #{offset}"
        + "</script>")
    List<String> selectBatchIdsPage(
        @Param("opType") String opType,
        @Param("status") String status,
        @Param("keywordPattern") String keywordPattern,
        @Param("limit") int limit,
        @Param("offset") long offset
    );

    /**
     * 查询指定虚拟节点集合各自最新的 {@code COMMITTED} 快照主键 ID
     *
     * @param nodeIds 目标虚拟节点 ID 集合（调用方须确保非空）
     * @return 节点 ID 与其最新已提交快照 ID 的投影列表
     */
    @Select("<script>"
        + "SELECT target_node_id, MAX(id) AS latest_snapshot_id FROM operation_snapshot "
        + "WHERE status = 'COMMITTED' AND target_node_id IN "
        + "<foreach collection='nodeIds' item='nodeId' open='(' separator=',' close=')'>#{nodeId}</foreach> "
        + "GROUP BY target_node_id"
        + "</script>")
    List<NodeLatestSnapshotProjection> selectLatestCommittedSnapshotIds(@Param("nodeIds") Collection<Long> nodeIds);

    /**
     * 检测已还原目录的 {@code RESTORE} 快照在还原后是否出现新增、未回滚的较新修改/迁入，
     * 或被更早批次在本次还原之后逆序回滚而重新放回的活跃子节点
     *
     * @param snapshotIds 待检查的 {@code RESTORE} 快照主键 ID 集合（调用方须确保非空）
     * @return 存在较新活跃子节点的快照主键 ID 列表（升序）
     */
    @Select("<script>"
        + "WITH RECURSIVE restore_roots AS ("
        + "SELECT os.id AS snapshot_id, os.created_at AS snap_created_at, vn.id AS root_id "
        + "FROM operation_snapshot os INNER JOIN virtual_node vn ON vn.id = os.target_node_id "
        + "WHERE os.id IN "
        + "<foreach collection='snapshotIds' item='sid' open='(' separator=',' close=')'>#{sid}</foreach> "
        + "AND os.op_type = 'RESTORE' AND os.status = 'COMMITTED' "
        + "AND vn.node_type = 'DIR' AND vn.status = 'ACTIVE'"
        + "), down_active AS ("
        + "SELECT r.snapshot_id, r.snap_created_at, r.root_id AS id, 0 AS depth, "
        + "ARRAY[r.root_id] AS visited, CAST(NULL AS TIMESTAMPTZ) AS created_at "
        + "FROM restore_roots r "
        + "UNION ALL "
        + "SELECT d.snapshot_id, d.snap_created_at, c.id, d.depth + 1, "
        + "d.visited || c.id, c.created_at "
        + "FROM virtual_node c INNER JOIN down_active d ON c.parent_id = d.id "
        + "WHERE c.status = 'ACTIVE' AND d.depth &lt; 1024 AND NOT (c.id = ANY(d.visited))"
        + ") "
        + "SELECT DISTINCT d.snapshot_id FROM down_active d "
        + "WHERE d.depth &gt; 0 AND ("
        + "d.created_at &gt; d.snap_created_at "
        + "OR EXISTS (SELECT 1 FROM operation_snapshot os2 WHERE os2.target_node_id = d.id "
        + "AND os2.status = 'COMMITTED' AND os2.id &gt; d.snapshot_id) "
        + "OR EXISTS (SELECT 1 FROM operation_snapshot os3 WHERE os3.target_node_id = d.id "
        + "AND os3.status = 'ROLLED_BACK' AND os3.rolled_back_at &gt; d.snap_created_at AND os3.id &lt; d.snapshot_id)"
        + ") "
        + "ORDER BY d.snapshot_id"
        + "</script>")
    List<Long> selectRestoreSnapshotIdsWithNewerChildren(@Param("snapshotIds") Collection<Long> snapshotIds);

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
