package com.multiclouddrive.source.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.multiclouddrive.source.entity.StorageHealthLog;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * 存储源健康采样日志 {@code storage_health_log} 表 Mapper 接口
 */
@Mapper
public interface StorageHealthLogMapper extends BaseMapper<StorageHealthLog> {

    /**
     * 按采样时间倒序查询指定存储源最近的健康采样记录
     *
     * @param storageSourceId 存储源 ID
     * @param limit           最大返回条数
     * @return 最近的健康采样记录列表
     */
    @Select("SELECT id, storage_source_id, probe_status, latency_ms, used_bytes, sampled_at "
            + "FROM storage_health_log WHERE storage_source_id = #{storageSourceId} "
            + "ORDER BY sampled_at DESC, id DESC LIMIT #{limit}")
    List<StorageHealthLog> selectRecentBySourceId(
            @Param("storageSourceId") Long storageSourceId,
            @Param("limit") int limit
    );
}
