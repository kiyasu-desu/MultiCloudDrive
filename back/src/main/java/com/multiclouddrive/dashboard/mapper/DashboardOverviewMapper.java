package com.multiclouddrive.dashboard.mapper;

import com.multiclouddrive.storage.model.HealthStatus;
import com.multiclouddrive.storage.model.StorageType;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import java.time.Instant;
import java.util.List;

/** 监控看板只读聚合 Mapper 接口（严禁查询 {@code encrypted_config}、{@code base_path} 与 {@code object_key}） */
@Mapper
public interface DashboardOverviewMapper {
    /**
     * 查询全部存储源的脱敏容量水位基础信息及纳管物理文件统计（按权重降序、主键升序）
     *
     * @return 按 {@code priority_weight DESC, id ASC} 排列的单源聚合行列表
     */
    @Select("SELECT ss.id, ss.name, ss.source_type, ss.priority_weight, ss.health_status, "
        + "ss.last_latency_ms, ss.last_probed_at, ss.total_bytes, ss.used_bytes, "
        + "COALESCE(fo_agg.managed_file_count, 0) AS managed_file_count, "
        + "COALESCE(fo_agg.managed_file_bytes, 0) AS managed_file_bytes "
        + "FROM storage_source ss "
        + "LEFT JOIN (SELECT storage_source_id, CAST(COUNT(1) AS BIGINT) AS managed_file_count, "
        + "CAST(COALESCE(SUM(file_size), 0) AS BIGINT) AS managed_file_bytes "
        + "FROM file_object GROUP BY storage_source_id) fo_agg"
        + " ON fo_agg.storage_source_id = ss.id "
        + "ORDER BY ss.priority_weight DESC, ss.id ASC")
    List<SourceCapacityRow> selectSourceCapacities();

    /**
     * 按主键查询脱敏存储源名称（不读取密文配置与基准路径）
     *
     * @param id 存储源主键 ID
     * @return 存储源名称，不存在时返回 {@code null}
     */
    @Select("SELECT name FROM storage_source WHERE id = #{id}")
    String selectSourceNameById(@Param("id") Long id);

    /**
     * 聚合活跃可达虚拟文件/目录、纳管物理对象与虚拟回收站空间统计
     *
     * @return 单行全局存储结构统计投影
     */
    @Select("WITH RECURSIVE active_dirs AS ("
        + "SELECT id, ARRAY[id] AS visited, 0 AS depth FROM virtual_node "
        + "WHERE parent_id = 0 AND node_type = 'DIR' AND status = 'ACTIVE' "
        + "UNION ALL "
        + "SELECT c.id, p.visited || c.id, p.depth + 1 FROM virtual_node c "
        + "INNER JOIN active_dirs p ON c.parent_id = p.id "
        + "WHERE c.node_type = 'DIR' AND c.status = 'ACTIVE' "
        + "AND p.depth < 1024 AND NOT (c.id = ANY(p.visited))"
        + "), recycled_tree AS ("
        + "SELECT id, node_type, file_object_id, 0 AS depth, ARRAY[id] AS visited FROM virtual_node "
        + "WHERE parent_id = 0 AND status = 'RECYCLED' "
        + "UNION ALL "
        + "SELECT c.id, c.node_type, c.file_object_id, p.depth + 1, p.visited || c.id "
        + "FROM virtual_node c INNER JOIN recycled_tree p ON c.parent_id = p.id "
        + "WHERE p.node_type = 'DIR' AND c.status = 'RECYCLED' "
        + "AND p.depth < 1024 AND NOT (c.id = ANY(p.visited))"
        + ") "
        + "SELECT "
        + "(SELECT CAST(COUNT(1) AS BIGINT) FROM virtual_node vn "
        + "WHERE vn.node_type = 'FILE' AND vn.status = 'ACTIVE' "
        + "AND (vn.parent_id = 0 OR vn.parent_id IN (SELECT id FROM active_dirs))) AS active_file_count, "
        + "(SELECT CAST(COUNT(1) AS BIGINT) FROM active_dirs) AS active_directory_count, "
        + "(SELECT CAST(COUNT(1) AS BIGINT) FROM file_object) AS physical_object_count, "
        + "(SELECT CAST(COUNT(1) AS BIGINT) FROM recycled_tree WHERE depth = 0) AS recycled_top_level_count, "
        + "(SELECT CAST(COUNT(1) AS BIGINT) FROM recycled_tree WHERE node_type = 'FILE') AS recycled_file_count, "
        + "(SELECT CAST(COALESCE(SUM(fo.file_size), 0) AS BIGINT) FROM recycled_tree rt "
        + "LEFT JOIN file_object fo ON rt.file_object_id = fo.id WHERE rt.node_type = 'FILE') AS recycled_bytes")
    StorageStatsRow selectStorageStats();

    /**
     * 聚合已提交的 {@code DEDUP_CLEAN} 快照累计批次数与清洗项数（自动剔除已回滚批次）
     *
     * @return 单行累计去重清洗统计投影
     */
    @Select("SELECT CAST(COUNT(DISTINCT batch_id) AS BIGINT) AS clean_batch_count, "
        + "CAST(COUNT(1) AS BIGINT) AS clean_item_count "
        + "FROM operation_snapshot WHERE op_type = 'DEDUP_CLEAN' AND status = 'COMMITTED'")
    DedupCleanStatsRow selectDedupCleanStats();
    /** 单存储源脱敏容量与纳管物理文件统计投影 */
    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    class SourceCapacityRow {
        /** 存储源主键 ID */
        private Long id;
        /** 存储源展示名称 */
        private String name;
        /** 存储源适配器类型 */
        private StorageType sourceType;
        /** 写入路由优先级权重 */
        private Integer priorityWeight;
        /** 当前健康状态 */
        private HealthStatus healthStatus;
        /** 最近一次探活耗时（毫秒） */
        private Integer lastLatencyMs;
        /** 最近一次探活时间 */
        private Instant lastProbedAt;
        /** 存储源总容量（字节） */
        private Long totalBytes;
        /** 存储源已使用容量（字节） */
        private Long usedBytes;
        /** 已纳管物理文件对象数量 */
        private Long managedFileCount;
        /** 已纳管物理文件对象总字节数 */
        private Long managedFileBytes;
    }

    /** 全局存储结构（活跃 VFS 与回收站）统计投影 */
    @Data
    class StorageStatsRow {
        /** 自根目录可达的活跃文件节点数 */
        private Long activeFileCount;
        /** 自根目录可达的活跃目录节点数 */
        private Long activeDirectoryCount;
        /** 纳管物理文件对象总数 */
        private Long physicalObjectCount;
        /** 回收站顶层条目数 */
        private Long recycledTopLevelCount;
        /** 回收站内文件节点总数（含目录子树） */
        private Long recycledFileCount;
        /** 回收站内文件占用总字节数 */
        private Long recycledBytes;
    }

    /** 已提交去重清洗快照累计统计投影 */
    @Data
    class DedupCleanStatsRow {
        /** 累计已提交去重清洗批次数 */
        private Long cleanBatchCount;
        /** 累计已提交去重清洗项数（文件级清理每项对应一条快照记录） */
        private Long cleanItemCount;
    }
}
