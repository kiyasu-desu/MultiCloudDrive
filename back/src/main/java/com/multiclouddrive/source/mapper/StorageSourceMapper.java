package com.multiclouddrive.source.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.multiclouddrive.source.entity.StorageSource;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * 异构存储源 {@code storage_source} 表 Mapper 接口
 */
@Mapper
public interface StorageSourceMapper extends BaseMapper<StorageSource> {

    /**
     * 统计指定存储源下已纳管的物理文件对象数量
     *
     * @param storageSourceId 存储源 ID
     * @return 关联的物理文件对象数量
     */
    @Select("SELECT COUNT(1) FROM file_object WHERE storage_source_id = #{storageSourceId}")
    long countFileObjects(@Param("storageSourceId") Long storageSourceId);

    /**
     * 汇总指定存储源下已纳管物理文件对象的总字节大小
     *
     * @param storageSourceId 存储源 ID
     * @return 已纳管文件总字节数，无记录时返回 0
     */
    @Select("SELECT CAST(COALESCE(SUM(file_size), 0) AS BIGINT) FROM file_object WHERE storage_source_id = #{storageSourceId}")
    long sumManagedFileBytes(@Param("storageSourceId") Long storageSourceId);

    /**
     * 加行级排他锁查询指定存储源，供更新、探活及存量扫描短事务串行化校验使用
     *
     * @param id 存储源主键 ID
     * @return 存储源实体，不存在时返回 {@code null}
     */
    @Select("SELECT id, name, source_type, base_path, encrypted_config, total_bytes, used_bytes, "
        + "priority_weight, health_status, last_latency_ms, last_probed_at, created_at, updated_at "
        + "FROM storage_source WHERE id = #{id} FOR UPDATE")
    StorageSource selectByIdForUpdate(@Param("id") Long id);
}
