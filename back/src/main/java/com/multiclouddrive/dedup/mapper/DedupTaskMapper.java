package com.multiclouddrive.dedup.mapper;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.multiclouddrive.dedup.entity.DedupTask;
import com.multiclouddrive.dedup.model.DedupScanCandidate;
import com.multiclouddrive.dedup.model.DedupTaskStatus;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.TreeSet;

/**
 * 查重扫描任务表 {@code dedup_task} Mapper 接口
 */
@Mapper
public interface DedupTaskMapper extends BaseMapper<DedupTask> {

    /**
     * 实时 {@code FOR SHARE} 复核单批最大节点 ID 数（远低于 PostgreSQL 65,535 绑定参数上限）
     */
    int RECHECK_BATCH_CHUNK_SIZE = 1000;

    /**
     * 跨源查重单任务触发与僵尸自愈共享的 PostgreSQL 事务级咨询锁键值
     */
    long DEDUP_SCAN_ADVISORY_LOCK_KEY = 638_401_001L;

    /**
     * 获取跨源查重事务级咨询锁（事务结束自动释放），用于串行化并发扫描触发与启动僵尸自愈
     *
     * @param lockKey 咨询锁键值
     * @return 固定返回 {@code 1}（规避 PostgreSQL {@code void} 返回值映射差异）
     */
    @Select("SELECT 1 FROM (SELECT pg_advisory_xact_lock(#{lockKey})) AS lock_guard")
    Integer acquireScanAdvisoryLock(@Param("lockKey") long lockKey);

    /**
     * 统计当前处于 {@code RUNNING} 状态的查重任务数量
     *
     * @return 运行中任务总数
     */
    @Select("SELECT COUNT(1) FROM dedup_task WHERE status = 'RUNNING'")
    long countRunningTasks();

    /**
     * 将遗留处于 {@code RUNNING} 状态的僵尸查重任务原子收敛为 {@code FAILED}
     *
     * @param errorMessage  脱敏失败原因
     * @param finishedAt    收尾时间
     * @param excludeTaskId 可选需排除的本进程在途活跃任务 ID
     * @return 受影响行数
     */
    @Update("<script>UPDATE dedup_task SET status = 'FAILED', "
        + "error_message = #{errorMessage,jdbcType=VARCHAR}, finished_at = #{finishedAt} "
        + "WHERE status = 'RUNNING' "
        + "<if test='excludeTaskId != null'>AND id &lt;&gt; #{excludeTaskId}</if></script>")
    int failStaleRunningTasks(
        @Param("errorMessage") String errorMessage,
        @Param("finishedAt") Instant finishedAt,
        @Param("excludeTaskId") Long excludeTaskId
    );

    /**
     * 将运行中查重任务原子收敛为 {@code FAILED} 终态并保留已有漏斗计数
     *
     * @param id           任务主键 ID
     * @param errorMessage 脱敏失败原因
     * @param finishedAt   任务结束时间
     * @return 受影响行数
     */
    @Update("UPDATE dedup_task SET status = 'FAILED', "
        + "error_message = #{errorMessage,jdbcType=VARCHAR}, finished_at = #{finishedAt} "
        + "WHERE id = #{id} AND status = 'RUNNING'")
    int markFailedPreservingMetrics(
        @Param("id") Long id,
        @Param("errorMessage") String errorMessage,
        @Param("finishedAt") Instant finishedAt
    );

    /**
     * 按开始时间与主键倒序查询最近的查重任务列表
     *
     * @param limit 最大返回条数（非正数时按 {@code 0} 处理）
     * @return 按 {@code started_at DESC, id DESC} 排列的任务列表
     */
    @Select("SELECT id, scope_source_id, status, scanned_files, l1_candidates, l2_candidates, "
        + "duplicate_groups, reclaimable_bytes, error_message, started_at, finished_at "
        + "FROM dedup_task ORDER BY started_at DESC, id DESC LIMIT GREATEST(0, #{limit})")
    List<DedupTask> selectRecentTasks(@Param("limit") int limit);

    /**
     * 按任务状态查询查重任务列表（按开始时间与主键倒序）
     *
     * @param status 任务执行状态
     * @return 符合状态的任务列表；状态为空时返回空列表
     */
    default List<DedupTask> selectByStatus(DedupTaskStatus status) {
        if (status == null) {
            return List.of();
        }
        return selectList(new LambdaQueryWrapper<DedupTask>()
            .eq(DedupTask::getStatus, status)
            .orderByDesc(DedupTask::getStartedAt)
            .orderByDesc(DedupTask::getId));
    }

    /**
     * 按任务状态查询最新一条查重任务记录
     *
     * @param status 任务执行状态
     * @return 最新的匹配任务，不存在或状态为空时返回 {@code null}
     */
    default DedupTask selectLatestByStatus(DedupTaskStatus status) {
        if (status == null) {
            return null;
        }
        List<DedupTask> tasks = selectList(new LambdaQueryWrapper<DedupTask>()
            .eq(DedupTask::getStatus, status)
            .orderByDesc(DedupTask::getStartedAt)
            .orderByDesc(DedupTask::getId)
            .last("LIMIT 1"));
        return tasks.isEmpty() ? null : tasks.getFirst();
    }

    /**
     * 查询纳入查重扫描的活跃非空文件候选（自顶向下递归校验祖先链全部处于 {@code ACTIVE} 状态）
     *
     * @param scopeSourceId 可选限定的存储源 ID（为空表示全库跨源扫描）
     * @return 按 {@code virtual_node.id ASC} 排列的候选文件列表
     */
    @Select("<script>"
        + "WITH RECURSIVE active_dirs AS ("
        + "SELECT id, ARRAY[id] AS visited, 0 AS depth FROM virtual_node "
        + "WHERE parent_id = 0 AND node_type = 'DIR' AND status = 'ACTIVE' "
        + "UNION ALL "
        + "SELECT c.id, p.visited || c.id, p.depth + 1 FROM virtual_node c "
        + "INNER JOIN active_dirs p ON c.parent_id = p.id "
        + "WHERE c.node_type = 'DIR' AND c.status = 'ACTIVE' "
        + "AND p.depth &lt; 1024 AND NOT (c.id = ANY(p.visited))"
        + ") "
        + "SELECT vn.id AS virtual_node_id, vn.logical_path, vn.created_at, "
        + "fo.id AS file_object_id, fo.storage_source_id, fo.object_key, "
        + "fo.file_size, fo.quick_hash, fo.sha256, "
        + "ss.health_status AS storage_health_status, "
        + "ss.priority_weight AS storage_priority_weight "
        + "FROM virtual_node vn "
        + "INNER JOIN file_object fo ON vn.file_object_id = fo.id "
        + "INNER JOIN storage_source ss ON fo.storage_source_id = ss.id "
        + "WHERE vn.node_type = 'FILE' AND vn.status = 'ACTIVE' "
        + "AND (vn.parent_id = 0 OR vn.parent_id IN (SELECT id FROM active_dirs)) "
        + "AND fo.file_size &gt; 0 "
        + "<if test='scopeSourceId != null'>AND fo.storage_source_id = #{scopeSourceId} </if>"
        + "ORDER BY vn.id ASC"
        + "</script>")
    List<DedupScanCandidate> selectScanCandidates(@Param("scopeSourceId") Long scopeSourceId);

    /**
     * 在短事务内按 {@code FOR SHARE OF vn} 复核候选虚拟节点仍处于活跃链路
     *
     * @param nodeIds 待复核的虚拟节点 ID 集合
     * @return 仍处于活跃状态且祖先链完整的候选列表；集合为空时返回空列表
     */
    default List<DedupScanCandidate> selectActiveCandidatesByNodeIdsForShare(Collection<Long> nodeIds) {
        if (nodeIds == null || nodeIds.isEmpty()) {
            return List.of();
        }
        TreeSet<Long> sortedUniqueIds = new TreeSet<>();
        for (Long nodeId : nodeIds) {
            if (nodeId != null) {
                sortedUniqueIds.add(nodeId);
            }
        }
        if (sortedUniqueIds.isEmpty()) {
            return List.of();
        }
        if (sortedUniqueIds.size() <= RECHECK_BATCH_CHUNK_SIZE) {
            return selectActiveCandidatesByNodeIdsForShareInternal(sortedUniqueIds);
        }
        List<Long> idList = new ArrayList<>(sortedUniqueIds);
        List<DedupScanCandidate> combined = new ArrayList<>(idList.size());
        for (int i = 0; i < idList.size(); i += RECHECK_BATCH_CHUNK_SIZE) {
            int end = Math.min(idList.size(), i + RECHECK_BATCH_CHUNK_SIZE);
            List<DedupScanCandidate> chunkRows = selectActiveCandidatesByNodeIdsForShareInternal(idList.subList(i, end));
            if (chunkRows != null && !chunkRows.isEmpty()) {
                combined.addAll(chunkRows);
            }
        }
        return combined;
    }

    /**
     * 内部 SQL 方法：锁定候选 {@code virtual_node} 行并实时联表查询当前状态
     *
     * @param nodeIds 非空虚拟节点 ID 集合
     * @return 按主键升序排列的实时活跃候选列表
     */
    @Select("<script>"
        + "WITH RECURSIVE active_dirs AS ("
        + "SELECT id, ARRAY[id] AS visited, 0 AS depth FROM virtual_node "
        + "WHERE parent_id = 0 AND node_type = 'DIR' AND status = 'ACTIVE' "
        + "UNION ALL "
        + "SELECT c.id, p.visited || c.id, p.depth + 1 FROM virtual_node c "
        + "INNER JOIN active_dirs p ON c.parent_id = p.id "
        + "WHERE c.node_type = 'DIR' AND c.status = 'ACTIVE' "
        + "AND p.depth &lt; 1024 AND NOT (c.id = ANY(p.visited))"
        + ") "
        + "SELECT vn.id AS virtual_node_id, vn.logical_path, vn.created_at, "
        + "fo.id AS file_object_id, fo.storage_source_id, fo.object_key, "
        + "fo.file_size, fo.quick_hash, fo.sha256, "
        + "ss.health_status AS storage_health_status, "
        + "ss.priority_weight AS storage_priority_weight "
        + "FROM virtual_node vn "
        + "INNER JOIN file_object fo ON vn.file_object_id = fo.id "
        + "INNER JOIN storage_source ss ON fo.storage_source_id = ss.id "
        + "WHERE vn.node_type = 'FILE' AND vn.status = 'ACTIVE' "
        + "AND (vn.parent_id = 0 OR vn.parent_id IN (SELECT id FROM active_dirs)) "
        + "AND fo.file_size &gt; 0 "
        + "AND vn.id IN "
        + "<foreach collection='nodeIds' item='nodeId' open='(' separator=',' close=')'>#{nodeId}</foreach> "
        + "ORDER BY vn.id ASC FOR SHARE OF vn"
        + "</script>")
    List<DedupScanCandidate> selectActiveCandidatesByNodeIdsForShareInternal(@Param("nodeIds") Collection<Long> nodeIds);

    /**
     * 更新运行中查重任务的漏斗阶段计数指标
     *
     * @param id           任务主键 ID
     * @param scannedFiles 扫描活跃文件总数
     * @param l1Candidates L1 大小初筛候选数
     * @param l2Candidates L2 快哈希筛选候选数
     * @return 受影响行数
     */
    @Update("UPDATE dedup_task "
        + "SET scanned_files = #{scannedFiles}, l1_candidates = #{l1Candidates}, l2_candidates = #{l2Candidates} "
        + "WHERE id = #{id} AND status = 'RUNNING'")
    int updateFunnelMetrics(
        @Param("id") Long id,
        @Param("scannedFiles") int scannedFiles,
        @Param("l1Candidates") int l1Candidates,
        @Param("l2Candidates") int l2Candidates
    );

    /**
     * 将运行中查重任务原子收敛为 {@code COMPLETED} 终态并回写汇总指标
     *
     * @param id               任务主键 ID
     * @param scannedFiles     扫描活跃文件总数
     * @param l1Candidates     L1 候选数
     * @param l2Candidates     L2 候选数
     * @param duplicateGroups  命中冗余簇总数
     * @param reclaimableBytes 按物理对象去重核算的可释放字节数
     * @param errorMessage     可选脱敏部分跳过告警摘要
     * @param finishedAt       任务完成时间
     * @return 受影响行数
     */
    @Update("UPDATE dedup_task "
        + "SET status = 'COMPLETED', scanned_files = #{scannedFiles}, l1_candidates = #{l1Candidates}, "
        + "l2_candidates = #{l2Candidates}, duplicate_groups = #{duplicateGroups}, "
        + "reclaimable_bytes = #{reclaimableBytes}, "
        + "error_message = #{errorMessage,jdbcType=VARCHAR}, finished_at = #{finishedAt} "
        + "WHERE id = #{id} AND status = 'RUNNING'")
    int markCompleted(
        @Param("id") Long id,
        @Param("scannedFiles") int scannedFiles,
        @Param("l1Candidates") int l1Candidates,
        @Param("l2Candidates") int l2Candidates,
        @Param("duplicateGroups") int duplicateGroups,
        @Param("reclaimableBytes") long reclaimableBytes,
        @Param("errorMessage") String errorMessage,
        @Param("finishedAt") Instant finishedAt
    );

    /**
     * 将运行中查重任务原子收敛为 {@code FAILED} 终态并记录脱敏失败原因
     *
     * @param id           任务主键 ID
     * @param scannedFiles 扫描活跃文件总数
     * @param l1Candidates L1 候选数
     * @param l2Candidates L2 候选数
     * @param errorMessage 脱敏失败原因
     * @param finishedAt   任务结束时间
     * @return 受影响行数
     */
    @Update("UPDATE dedup_task "
        + "SET status = 'FAILED', scanned_files = #{scannedFiles}, l1_candidates = #{l1Candidates}, "
        + "l2_candidates = #{l2Candidates}, "
        + "error_message = #{errorMessage,jdbcType=VARCHAR}, finished_at = #{finishedAt} "
        + "WHERE id = #{id} AND status = 'RUNNING'")
    int markFailed(
        @Param("id") Long id,
        @Param("scannedFiles") int scannedFiles,
        @Param("l1Candidates") int l1Candidates,
        @Param("l2Candidates") int l2Candidates,
        @Param("errorMessage") String errorMessage,
        @Param("finishedAt") Instant finishedAt
    );
}
