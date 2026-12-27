package com.multiclouddrive.vfs.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.multiclouddrive.vfs.entity.FileObject;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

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
}
