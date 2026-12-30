package com.multiclouddrive.dedup.mapper;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.multiclouddrive.dedup.entity.DedupGroup;
import com.multiclouddrive.dedup.model.DedupMatchType;
import lombok.Data;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * 重复文件冗余簇表 {@code dedup_group} Mapper 接口
 */
@Mapper
public interface DedupGroupMapper extends BaseMapper<DedupGroup> {

    /**
     * 查询指定查重任务产出的全部冗余簇（按可释放空间倒序、主键升序）
     *
     * @param taskId 查重任务 ID
     * @return 冗余簇列表；任务 ID 为空时返回空列表
     */
    default List<DedupGroup> selectByTaskId(Long taskId) {
        if (taskId == null) {
            return List.of();
        }
        return selectList(new LambdaQueryWrapper<DedupGroup>()
            .eq(DedupGroup::getTaskId, taskId)
            .orderByDesc(DedupGroup::getReclaimableBytes)
            .orderByAsc(DedupGroup::getId));
    }

    /**
     * 统计指定查重任务产出的冗余簇数量
     *
     * @param taskId 查重任务 ID
     * @return 冗余簇总数；任务 ID 为空时返回 {@code 0}
     */
    default long countByTaskId(Long taskId) {
        if (taskId == null) {
            return 0L;
        }
        Long count = selectCount(new LambdaQueryWrapper<DedupGroup>()
            .eq(DedupGroup::getTaskId, taskId));
        return count == null ? 0L : count;
    }

    /**
     * 实时聚合指定查重任务下全部冗余簇的待处理/已处理数与剩余可释放空间
     *
     * @param taskId 查重任务 ID
     * @return 任务级实时汇总行
     */
    @Select("WITH group_stats AS ("
        + "SELECT dg.id, dg.reclaimable_bytes, "
        + "COUNT(vn.id) FILTER (WHERE vn.status = 'ACTIVE') AS active_file_count, "
        + "GREATEST(0, COALESCE(COUNT(DISTINCT fo.id) FILTER (WHERE vn.status = 'ACTIVE'), 0) - 1) "
        + "* dg.file_size AS remaining_reclaimable_bytes "
        + "FROM dedup_group dg "
        + "LEFT JOIN dedup_group_item dgi ON dgi.group_id = dg.id "
        + "LEFT JOIN virtual_node vn ON vn.id = dgi.virtual_node_id "
        + "LEFT JOIN file_object fo ON fo.id = vn.file_object_id "
        + "WHERE dg.task_id = #{taskId} "
        + "GROUP BY dg.id"
        + ") "
        + "SELECT CAST(COUNT(1) AS INT) AS total_groups, "
        + "CAST(COUNT(1) FILTER (WHERE active_file_count >= 2) AS INT) AS pending_groups, "
        + "CAST(COUNT(1) FILTER (WHERE active_file_count <= 1) AS INT) AS resolved_groups, "
        + "CAST(COALESCE(SUM(reclaimable_bytes), 0) AS BIGINT) AS initial_reclaimable_bytes, "
        + "CAST(COALESCE(SUM(remaining_reclaimable_bytes), 0) AS BIGINT) AS remaining_reclaimable_bytes "
        + "FROM group_stats")
    TaskSummaryRow selectTaskGroupSummary(@Param("taskId") Long taskId);

    /**
     * 按关键词、存储源及实时状态筛选统计命中冗余簇总数
     *
     * @param taskId          查重任务 ID
     * @param keywordPattern  已转义通配符并包裹 {@code %} 的大小写不敏感匹配模式（可空）
     * @param storageSourceId 可选限定包含该存储源副本的冗余簇
     * @param status          簇实时状态过滤（{@code ALL} / {@code PENDING} / {@code RESOLVED}）
     * @return 命中筛选条件的冗余簇总数
     */
    @Select("<script>"
        + "WITH group_stats AS ("
        + "SELECT dg.id, dg.fingerprint, "
        + "COUNT(vn.id) FILTER (WHERE vn.status = 'ACTIVE') AS active_file_count "
        + "FROM dedup_group dg "
        + "LEFT JOIN dedup_group_item dgi ON dgi.group_id = dg.id "
        + "LEFT JOIN virtual_node vn ON vn.id = dgi.virtual_node_id "
        + "WHERE dg.task_id = #{taskId} "
        + "GROUP BY dg.id"
        + ") "
        + "SELECT COUNT(1) FROM group_stats gs "
        + "<where>"
        + "<if test=\"status == 'PENDING'\">gs.active_file_count &gt;= 2 </if>"
        + "<if test=\"status == 'RESOLVED'\">gs.active_file_count &lt;= 1 </if>"
        + "<if test='storageSourceId != null'>"
        + "AND EXISTS (SELECT 1 FROM dedup_group_item i "
        + "INNER JOIN virtual_node n ON n.id = i.virtual_node_id "
        + "INNER JOIN file_object f ON f.id = n.file_object_id "
        + "WHERE i.group_id = gs.id AND f.storage_source_id = #{storageSourceId}) "
        + "</if>"
        + "<if test='keywordPattern != null'>"
        + "AND (gs.fingerprint ILIKE #{keywordPattern} ESCAPE '\\' "
        + "OR EXISTS (SELECT 1 FROM dedup_group_item i "
        + "INNER JOIN virtual_node n ON n.id = i.virtual_node_id "
        + "WHERE i.group_id = gs.id "
        + "AND (n.name ILIKE #{keywordPattern} ESCAPE '\\' "
        + "OR n.logical_path ILIKE #{keywordPattern} ESCAPE '\\'))) "
        + "</if>"
        + "</where>"
        + "</script>")
    long countGroups(
        @Param("taskId") Long taskId,
        @Param("keywordPattern") String keywordPattern,
        @Param("storageSourceId") Long storageSourceId,
        @Param("status") String status
    );

    /**
     * 两段式查询第一阶段：按筛选条件与白名单排序键分页查询冗余簇实时统计行
     *
     * @param taskId          查重任务 ID
     * @param keywordPattern  已转义通配符的匹配模式（可空）
     * @param storageSourceId 可选存储源过滤 ID
     * @param status          簇实时状态过滤（{@code ALL} / {@code PENDING} / {@code RESOLVED}）
     * @param sortKey         白名单排序键
     * @param limit           单页最大条数
     * @param offset          偏移量
     * @return 当前页冗余簇统计行列表
     */
    @Select("<script>"
        + "WITH group_stats AS ("
        + "SELECT dg.id, dg.task_id, dg.match_type, dg.fingerprint, dg.file_size, "
        + "dg.file_count, dg.reclaimable_bytes, "
        + "CAST(COUNT(vn.id) FILTER (WHERE vn.status = 'ACTIVE') AS INT) AS active_file_count, "
        + "CAST(GREATEST(0, COALESCE(COUNT(DISTINCT fo.id) FILTER (WHERE vn.status = 'ACTIVE'), 0) - 1) "
        + "* dg.file_size AS BIGINT) AS remaining_reclaimable_bytes "
        + "FROM dedup_group dg "
        + "LEFT JOIN dedup_group_item dgi ON dgi.group_id = dg.id "
        + "LEFT JOIN virtual_node vn ON vn.id = dgi.virtual_node_id "
        + "LEFT JOIN file_object fo ON fo.id = vn.file_object_id "
        + "WHERE dg.task_id = #{taskId} "
        + "GROUP BY dg.id"
        + ") "
        + "SELECT gs.id, gs.task_id, gs.match_type, gs.fingerprint, gs.file_size, "
        + "gs.file_count, gs.reclaimable_bytes, gs.active_file_count, gs.remaining_reclaimable_bytes "
        + "FROM group_stats gs "
        + "<where>"
        + "<if test=\"status == 'PENDING'\">gs.active_file_count &gt;= 2 </if>"
        + "<if test=\"status == 'RESOLVED'\">gs.active_file_count &lt;= 1 </if>"
        + "<if test='storageSourceId != null'>"
        + "AND EXISTS (SELECT 1 FROM dedup_group_item i "
        + "INNER JOIN virtual_node n ON n.id = i.virtual_node_id "
        + "INNER JOIN file_object f ON f.id = n.file_object_id "
        + "WHERE i.group_id = gs.id AND f.storage_source_id = #{storageSourceId}) "
        + "</if>"
        + "<if test='keywordPattern != null'>"
        + "AND (gs.fingerprint ILIKE #{keywordPattern} ESCAPE '\\' "
        + "OR EXISTS (SELECT 1 FROM dedup_group_item i "
        + "INNER JOIN virtual_node n ON n.id = i.virtual_node_id "
        + "WHERE i.group_id = gs.id "
        + "AND (n.name ILIKE #{keywordPattern} ESCAPE '\\' "
        + "OR n.logical_path ILIKE #{keywordPattern} ESCAPE '\\'))) "
        + "</if>"
        + "</where> "
        + "<choose>"
        + "<when test=\"sortKey == 'RECLAIMABLE_BYTES_ASC'\">ORDER BY gs.remaining_reclaimable_bytes ASC, gs.reclaimable_bytes ASC, gs.id ASC</when>"
        + "<when test=\"sortKey == 'FILE_SIZE_DESC'\">ORDER BY gs.file_size DESC, gs.id ASC</when>"
        + "<when test=\"sortKey == 'FILE_SIZE_ASC'\">ORDER BY gs.file_size ASC, gs.id ASC</when>"
        + "<when test=\"sortKey == 'FILE_COUNT_DESC'\">ORDER BY gs.active_file_count DESC, gs.file_count DESC, gs.id ASC</when>"
        + "<when test=\"sortKey == 'FILE_COUNT_ASC'\">ORDER BY gs.active_file_count ASC, gs.file_count ASC, gs.id ASC</when>"
        + "<otherwise>ORDER BY gs.remaining_reclaimable_bytes DESC, gs.reclaimable_bytes DESC, gs.id ASC</otherwise>"
        + "</choose> "
        + "LIMIT #{limit} OFFSET #{offset}"
        + "</script>")
    List<GroupPageRow> selectGroupPage(
        @Param("taskId") Long taskId,
        @Param("keywordPattern") String keywordPattern,
        @Param("storageSourceId") Long storageSourceId,
        @Param("status") String status,
        @Param("sortKey") String sortKey,
        @Param("limit") int limit,
        @Param("offset") long offset
    );

    /**
     * 查重任务级冗余簇实时汇总投影
     */
    @Data
    class TaskSummaryRow {

        /**
         * 任务产出的冗余簇总数
         */
        private Integer totalGroups;

        /**
         * 仍待处理的冗余簇数（活跃副本 ≥ 2）
         */
        private Integer pendingGroups;

        /**
         * 已解决的冗余簇数（活跃副本 ≤ 1）
         */
        private Integer resolvedGroups;

        /**
         * 扫描完成时的初始可释放空间（字节）
         */
        private Long initialReclaimableBytes;

        /**
         * 按当前活跃物理对象实时核算的剩余可释放空间（字节）
         */
        private Long remainingReclaimableBytes;
    }

    /**
     * 分页阶段一查询返回的冗余簇与实时统计投影
     */
    @Data
    class GroupPageRow {

        /**
         * 冗余簇主键 ID
         */
        private Long id;

        /**
         * 所属查重任务 ID
         */
        private Long taskId;

        /**
         * 匹配维度类型
         */
        private DedupMatchType matchType;

        /**
         * 特征指纹
         */
        private String fingerprint;

        /**
         * 单文件字节大小
         */
        private Long fileSize;

        /**
         * 扫描时的初始副本数量
         */
        private Integer fileCount;

        /**
         * 扫描时的初始可释放空间（字节）
         */
        private Long reclaimableBytes;

        /**
         * 当前实时 {@code ACTIVE} 副本数量
         */
        private Integer activeFileCount;

        /**
         * 当前实时剩余可释放空间（字节）
         */
        private Long remainingReclaimableBytes;
    }
}
