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
    @Select("SELECT COALESCE(SUM(file_size), 0) FROM file_object WHERE storage_source_id = #{storageSourceId}")
    long sumManagedFileBytes(@Param("storageSourceId") Long storageSourceId);
}
