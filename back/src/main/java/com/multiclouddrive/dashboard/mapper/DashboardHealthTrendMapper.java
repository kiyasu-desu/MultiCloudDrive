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

/** 监控看板存储源健康与延迟趋势只读聚合 Mapper 接口（零 N+1、不读取敏感列） */
@Mapper
public interface DashboardHealthTrendMapper {

    /**
     * 批量查询全窗口各存储源健康采样汇总统计（含无采样源，按权重降序、主键升序）
     *
     * @param from            窗口起始时间（含）
     * @param to              窗口结束时间（含）
     * @param storageSourceId 可选限定的存储源 ID（为空表示全部存储源）
     * @return 按 {@code priority_weight DESC, id ASC} 排列的单源全窗口汇总行列表
     */
    @Select("<script>"
        + "SELECT ss.id AS storage_source_id, ss.name AS storage_source_name, ss.source_type, "
        + "ss.priority_weight, ss.health_status, "
        + "CAST(COUNT(shl.id) AS BIGINT) AS total_sample_count, "
        + "CAST(COUNT(shl.id) FILTER (WHERE shl.probe_status = 'ONLINE') AS BIGINT) AS online_count, "
        + "CAST(COUNT(shl.id) FILTER (WHERE shl.probe_status = 'DEGRADED') AS BIGINT) AS degraded_count, "
        + "CAST(COUNT(shl.id) FILTER (WHERE shl.probe_status = 'OFFLINE') AS BIGINT) AS offline_count, "
        + "CAST(AVG(shl.latency_ms) AS DOUBLE PRECISION) AS avg_latency_ms, "
        + "MAX(shl.latency_ms) AS max_latency_ms "
        + "FROM storage_source ss "
        + "LEFT JOIN storage_health_log shl ON shl.storage_source_id = ss.id "
        + "AND shl.sampled_at &gt;= #{from} AND shl.sampled_at &lt;= #{to} "
        + "<where><if test='storageSourceId != null'>ss.id = #{storageSourceId}</if></where> "
        + "GROUP BY ss.id, ss.name, ss.source_type, ss.priority_weight, ss.health_status "
        + "ORDER BY ss.priority_weight DESC, ss.id ASC"
        + "</script>")
    List<TrendSourceSummaryRow> selectSourceWindowSummaries(
        @Param("from") Instant from,
        @Param("to") Instant to,
        @Param("storageSourceId") Long storageSourceId
    );

    /**
     * 通过 {@code CROSS JOIN LATERAL} 命中 {@code idx_health_log_source_time} 索引，
     * 单次批量查询各存储源窗口内最近 {@code limitPerSource} 条采样点并按时间正序返回
     *
     * @param from            窗口起始时间（含）
     * @param to              窗口结束时间（含）
     * @param storageSourceId 可选限定的存储源 ID（为空表示全部存储源）
     * @param limitPerSource  每个存储源最多保留的最新采样点数
     * @return 按存储源 ID、采样时间、日志主键升序排列的限流采样点列表
     */
    @Select("<script>"
        + "SELECT p.storage_source_id, p.probe_status, p.latency_ms, p.used_bytes, p.sampled_at "
        + "FROM storage_source ss "
        + "CROSS JOIN LATERAL ("
        + "SELECT id, storage_source_id, probe_status, latency_ms, used_bytes, sampled_at "
        + "FROM storage_health_log shl "
        + "WHERE shl.storage_source_id = ss.id "
        + "AND shl.sampled_at &gt;= #{from} AND shl.sampled_at &lt;= #{to} "
        + "ORDER BY shl.sampled_at DESC, shl.id DESC "
        + "LIMIT #{limitPerSource}"
        + ") p "
        + "<where><if test='storageSourceId != null'>ss.id = #{storageSourceId}</if></where> "
        + "ORDER BY p.storage_source_id ASC, p.sampled_at ASC, p.id ASC"
        + "</script>")
    List<TrendPointRow> selectLimitedTrendPoints(
        @Param("from") Instant from,
        @Param("to") Instant to,
        @Param("storageSourceId") Long storageSourceId,
        @Param("limitPerSource") int limitPerSource
    );

    /** 存储源全窗口健康采样汇总投影（含脱敏基础信息） */
    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    class TrendSourceSummaryRow {

        /** 存储源主键 ID */
        private Long storageSourceId;

        /** 存储源展示名称 */
        private String storageSourceName;

        /** 存储源类型 */
        private StorageType sourceType;

        /** 写入路由优先级权重 */
        private Integer priorityWeight;

        /** 当前健康状态 */
        private HealthStatus healthStatus;

        /** 全窗口采样总数 */
        private Long totalSampleCount;

        /** 全窗口在线样本数 */
        private Long onlineCount;

        /** 全窗口降级样本数 */
        private Long degradedCount;

        /** 全窗口离线样本数 */
        private Long offlineCount;

        /** 全窗口平均响应延迟（毫秒） */
        private Double avgLatencyMs;

        /** 全窗口最大响应延迟（毫秒） */
        private Integer maxLatencyMs;
    }

    /** 窗口内限流采样点投影 */
    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    class TrendPointRow {

        /** 存储源主键 ID */
        private Long storageSourceId;

        /** 采样探活状态 */
        private HealthStatus probeStatus;

        /** 响应延迟（毫秒） */
        private Integer latencyMs;

        /** 采样时已用空间（字节） */
        private Long usedBytes;

        /** 采样时间 */
        private Instant sampledAt;
    }
}
