package com.multiclouddrive.vfs.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.multiclouddrive.vfs.entity.FileObject;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.Instant;
import java.util.Collection;
import java.util.List;

/**
 * 物理文件对象 {@code file_object} 表 Mapper 接口
 */
@Mapper
public interface FileObjectMapper extends BaseMapper<FileObject> {

    /**
     * 按对象键批次查询指定存储源下已纳管的对象键列表（命中 {@code uk_file_obj_source_key} 唯一索引）
     *
     * @param storageSourceId 存储源 ID
     * @param objectKeys      待检查的候选对象键集合（调用方须确保非空）
     * @return 已存在于数据库中的对象键列表
     */
    @Select("<script>"
        + "SELECT object_key FROM file_object "
        + "WHERE storage_source_id = #{storageSourceId} "
        + "AND object_key IN "
        + "<foreach collection='objectKeys' item='key' open='(' separator=',' close=')'>"
        + "#{key}"
        + "</foreach>"
        + "</script>")
    List<String> selectExistingObjectKeys(
        @Param("storageSourceId") Long storageSourceId,
        @Param("objectKeys") Collection<String> objectKeys
    );

    /**
     * 汇总指定存储源下所有物理文件对象的总字节大小
     *
     * @param storageSourceId 存储源 ID
     * @return 已纳管文件总字节数，无记录时返回 0
     */
    @Select("SELECT CAST(COALESCE(SUM(file_size), 0) AS BIGINT) FROM file_object WHERE storage_source_id = #{storageSourceId}")
    long sumFileSizeByStorageSourceId(@Param("storageSourceId") Long storageSourceId);

    /**
     * 查询指定物理文件对象集合所属的去重存储源 ID（按主键升序）
     *
     * @param ids 物理文件对象 ID 集合（调用方须确保非空）
     * @return 去重且按主键升序排列的存储源 ID 列表
     */
    @Select("<script>"
        + "SELECT DISTINCT storage_source_id FROM file_object WHERE id IN "
        + "<foreach collection='ids' item='id' open='(' separator=',' close=')'>#{id}</foreach> "
        + "ORDER BY storage_source_id"
        + "</script>")
    List<Long> selectStorageSourceIdsByFileObjectIds(@Param("ids") Collection<Long> ids);

    /**
     * 按主键升序加排他锁查询指定物理文件对象集合
     *
     * @param ids 物理文件对象 ID 集合（调用方须确保非空）
     * @return 按主键升序排列并已加 {@code FOR UPDATE} 锁的文件对象列表
     */
    @Select("<script>"
        + "SELECT id, storage_source_id, object_key, file_size, quick_hash, sha256, mime_type, "
        + "ref_count, created_at, updated_at FROM file_object WHERE id IN "
        + "<foreach collection='ids' item='id' open='(' separator=',' close=')'>#{id}</foreach> "
        + "ORDER BY id FOR UPDATE"
        + "</script>")
    List<FileObject> selectByIdsForUpdate(@Param("ids") Collection<Long> ids);

    /**
     * 原子扣减物理文件对象引用计数（下限钳制为 {@code 0}）
     *
     * @param id        物理文件对象主键 ID
     * @param delta     扣减量（须为正整数）
     * @param updatedAt 更新时间
     * @return 受影响行数（对象不存在时返回 {@code 0}）
     */
    @Update("UPDATE file_object SET ref_count = GREATEST(0, ref_count - #{delta}), updated_at = #{updatedAt} "
        + "WHERE id = #{id}")
    int decrementRefCount(@Param("id") Long id, @Param("delta") int delta, @Param("updatedAt") Instant updatedAt);

    /**
     * 统计仍指向指定物理文件对象的非 {@code PURGED} 虚拟节点数量
     *
     * @param fileObjectId 物理文件对象主键 ID
     * @return 未彻底销毁的关联节点数量
     */
    @Select("SELECT COUNT(1) FROM virtual_node WHERE file_object_id = #{fileObjectId} AND status <> 'PURGED'")
    long countNonPurgedVirtualNodes(@Param("fileObjectId") Long fileObjectId);

    /**
     * 仅在引用计数已归零且不存在任何虚拟节点引用时删除物理文件对象元数据记录
     *
     * @param id 物理文件对象主键 ID
     * @return 受影响行数（不满足安全删除条件时返回 {@code 0}）
     */
    @Delete("DELETE FROM file_object WHERE id = #{id} AND ref_count = 0 "
        + "AND NOT EXISTS (SELECT 1 FROM virtual_node WHERE file_object_id = #{id})")
    int deleteIfZeroRefCount(@Param("id") Long id);

    /**
     * 仅在 {@code quick_hash} 为空时回写 L2 快速预哈希
     *
     * @param id        物理文件对象主键 ID
     * @param quickHash 64 位小写十六进制快速预哈希
     * @param updatedAt 更新时间
     * @return 受影响行数（已有值或对象不存在时返回 {@code 0}）
     */
    @Update("UPDATE file_object SET quick_hash = #{quickHash}, updated_at = #{updatedAt} "
        + "WHERE id = #{id} AND quick_hash IS NULL")
    int updateQuickHashIfAbsent(
        @Param("id") Long id,
        @Param("quickHash") String quickHash,
        @Param("updatedAt") Instant updatedAt
    );

    /**
     * 仅在 {@code quick_hash} 或 {@code sha256} 任一为空时原子回填缺失哈希（不覆盖已有非空值）
     *
     * @param id        物理文件对象主键 ID
     * @param quickHash 64 位小写十六进制快速预哈希
     * @param sha256    64 位小写十六进制全量 SHA-256 哈希
     * @param updatedAt 更新时间
     * @return 受影响行数（双哈希均已存在或对象不存在时返回 {@code 0}）
     */
    @Update("UPDATE file_object "
        + "SET quick_hash = COALESCE(quick_hash, #{quickHash}), "
        + "sha256 = COALESCE(sha256, #{sha256}), "
        + "updated_at = #{updatedAt} "
        + "WHERE id = #{id} AND (quick_hash IS NULL OR sha256 IS NULL)")
    int updateDualHashIfAbsent(
        @Param("id") Long id,
        @Param("quickHash") String quickHash,
        @Param("sha256") String sha256,
        @Param("updatedAt") Instant updatedAt
    );

    /**
     * 仅在 {@code sha256} 为空时回写 L3 全量 SHA-256 哈希
     *
     * @param id        物理文件对象主键 ID
     * @param sha256    64 位小写十六进制全量 SHA-256 哈希
     * @param updatedAt 更新时间
     * @return 受影响行数（已有值或对象不存在时返回 {@code 0}）
     */
    @Update("UPDATE file_object SET sha256 = #{sha256}, updated_at = #{updatedAt} "
        + "WHERE id = #{id} AND sha256 IS NULL")
    int updateSha256IfAbsent(
        @Param("id") Long id,
        @Param("sha256") String sha256,
        @Param("updatedAt") Instant updatedAt
    );
}
