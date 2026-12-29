package com.multiclouddrive.source.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.multiclouddrive.source.entity.StorageSource;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.Instant;
import java.util.Collection;
import java.util.List;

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

    /**
     * 原子累加指定存储源的已使用容量字节数并刷新更新时间
     *
     * @param id         存储源主键 ID
     * @param deltaBytes 本次新增写入的字节增量
     * @param updatedAt  更新时间
     * @return 受影响行数（存储源不存在时返回 {@code 0}）
     */
    @Update("UPDATE storage_source "
        + "SET used_bytes = used_bytes + #{deltaBytes}, updated_at = #{updatedAt} "
        + "WHERE id = #{id}")
    int incrementUsedBytes(
        @Param("id") Long id,
        @Param("deltaBytes") long deltaBytes,
        @Param("updatedAt") Instant updatedAt
    );

    /**
     * 按主键升序加排他锁批量查询存储源实体
     *
     * @param ids 存储源主键 ID 集合（调用方须确保非空）
     * @return 按主键升序排列并已加 {@code FOR UPDATE} 锁的存储源列表
     */
    @Select("<script>"
        + "SELECT id, name, source_type, base_path, encrypted_config, total_bytes, used_bytes, "
        + "priority_weight, health_status, last_latency_ms, last_probed_at, created_at, updated_at "
        + "FROM storage_source WHERE id IN "
        + "<foreach collection='ids' item='id' open='(' separator=',' close=')'>#{id}</foreach> "
        + "ORDER BY id FOR UPDATE"
        + "</script>")
    List<StorageSource> selectByIdsForUpdate(@Param("ids") Collection<Long> ids);

    /**
     * 原子回退指定存储源的已使用容量字节数（下限钳制为 {@code 0}）并刷新更新时间
     *
     * @param id         存储源主键 ID
     * @param deltaBytes 本次释放的字节数
     * @param updatedAt  更新时间
     * @return 受影响行数（存储源不存在时返回 {@code 0}）
     */
    @Update("UPDATE storage_source "
        + "SET used_bytes = GREATEST(0, used_bytes - #{deltaBytes}), updated_at = #{updatedAt} "
        + "WHERE id = #{id}")
    int decrementUsedBytes(
        @Param("id") Long id,
        @Param("deltaBytes") long deltaBytes,
        @Param("updatedAt") Instant updatedAt
    );
}
