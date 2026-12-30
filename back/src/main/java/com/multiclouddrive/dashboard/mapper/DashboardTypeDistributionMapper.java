package com.multiclouddrive.dashboard.mapper;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/** 监控看板文件类型分布只读聚合 Mapper 接口（不读取敏感列） */
@Mapper
public interface DashboardTypeDistributionMapper {

    /**
     * 按主键查询脱敏存储源名称（不读取密文配置与基准路径）
     *
     * @param id 存储源主键 ID
     * @return 存储源名称，不存在时返回 {@code null}
     */
    @Select("SELECT name FROM storage_source WHERE id = #{id}")
    String selectSourceNameById(@Param("id") Long id);

    /**
     * 按 MIME 类型与文件名扩展名预聚合活跃可达文件的文件数与字节数
     * <br>
     * 仅统计自根目录经活跃目录链可达的 {@code ACTIVE} 文件，排除回收站、已销毁与孤儿节点；
     * 扩展名采用与 {@code VfsMimeTypeResolver} 一致的规则（隐藏文件、无扩展名与点号结尾视为无扩展名）。
     *
     * @param storageSourceId 可选限定的存储源 ID（为空表示全平台）
     * @return 按 {@code (LOWER(mime_type), lower_ext)} 聚合的统计行列表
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
        + "), active_files AS ("
        + "SELECT LOWER(fo.mime_type) AS normalized_mime, "
        + "CASE WHEN trimmed.last_dot_pos &gt; 1 AND trimmed.last_dot_pos &lt; LENGTH(trimmed.trimmed_name) "
        + "THEN LOWER(SUBSTRING(trimmed.trimmed_name FROM trimmed.last_dot_pos + 1)) "
        + "ELSE '' END AS lower_ext, "
        + "fo.file_size "
        + "FROM virtual_node vn "
        + "INNER JOIN file_object fo ON vn.file_object_id = fo.id "
        + "CROSS JOIN LATERAL ("
        + "SELECT trimmed_name, "
        + "CASE WHEN POSITION('.' IN REVERSE(trimmed_name)) &gt; 0 "
        + "THEN LENGTH(trimmed_name) - POSITION('.' IN REVERSE(trimmed_name)) + 1 "
        + "ELSE 0 END AS last_dot_pos "
        + "FROM (SELECT BTRIM(vn.name, CHR(32) || CHR(9) || CHR(13) || CHR(10)) AS trimmed_name) t"
        + ") trimmed "
        + "WHERE vn.node_type = 'FILE' AND vn.status = 'ACTIVE' "
        + "AND (vn.parent_id = 0 OR vn.parent_id IN (SELECT id FROM active_dirs)) "
        + "<if test='storageSourceId != null'>AND fo.storage_source_id = #{storageSourceId} </if>"
        + ") "
        + "SELECT normalized_mime AS mime_type, lower_ext AS extension, "
        + "CAST(COUNT(1) AS BIGINT) AS file_count, "
        + "CAST(COALESCE(SUM(file_size), 0) AS BIGINT) AS total_bytes "
        + "FROM active_files GROUP BY normalized_mime, lower_ext"
        + "</script>")
    List<MimeExtensionAggregateRow> selectActiveFileAggregates(@Param("storageSourceId") Long storageSourceId);

    /** 按 MIME 类型与扩展名预聚合的活跃文件统计投影 */
    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    class MimeExtensionAggregateRow {

        /** 小写 MIME 类型 */
        private String mimeType;
        /** 小写扩展名（不含前导点，无扩展名为空字符串） */
        private String extension;
        /** 文件数量 */
        private Long fileCount;
        /** 文件总字节数 */
        private Long totalBytes;
    }
}
