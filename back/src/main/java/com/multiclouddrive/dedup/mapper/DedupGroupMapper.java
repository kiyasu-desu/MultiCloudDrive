package com.multiclouddrive.dedup.mapper;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.multiclouddrive.dedup.entity.DedupGroup;
import org.apache.ibatis.annotations.Mapper;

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
}
