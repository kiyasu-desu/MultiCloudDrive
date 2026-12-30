package com.multiclouddrive.dedup.mapper;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.multiclouddrive.dedup.entity.DedupTask;
import com.multiclouddrive.dedup.model.DedupTaskStatus;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * 查重扫描任务表 {@code dedup_task} Mapper 接口
 */
@Mapper
public interface DedupTaskMapper extends BaseMapper<DedupTask> {

    /**
     * 按开始时间与主键倒序查询最近的查重任务列表
     *
     * @param limit 最大返回条数（非正数时按 {@code 0} 处理）
     * @return 按 {@code started_at DESC, id DESC} 排列的任务列表
     */
    @Select("SELECT id, scope_source_id, status, scanned_files, l1_candidates, l2_candidates, "
        + "duplicate_groups, reclaimable_bytes, error_message, started_at, finished_at "
        + "FROM dedup_task ORDER BY started_at DESC, id DESC LIMIT GREATEST(0, #{limit})")
    List<DedupTask> selectRecentTasks(@Param("limit") int limit);

    /**
     * 按任务状态查询查重任务列表（按开始时间与主键倒序）
     *
     * @param status 任务执行状态
     * @return 符合状态的任务列表；状态为空时返回空列表
     */
    default List<DedupTask> selectByStatus(DedupTaskStatus status) {
        if (status == null) {
            return List.of();
        }
        return selectList(new LambdaQueryWrapper<DedupTask>()
            .eq(DedupTask::getStatus, status)
            .orderByDesc(DedupTask::getStartedAt)
            .orderByDesc(DedupTask::getId));
    }

    /**
     * 按任务状态查询最新一条查重任务记录
     *
     * @param status 任务执行状态
     * @return 最新的匹配任务，不存在或状态为空时返回 {@code null}
     */
    default DedupTask selectLatestByStatus(DedupTaskStatus status) {
        if (status == null) {
            return null;
        }
        List<DedupTask> tasks = selectList(new LambdaQueryWrapper<DedupTask>()
            .eq(DedupTask::getStatus, status)
            .orderByDesc(DedupTask::getStartedAt)
            .orderByDesc(DedupTask::getId)
            .last("LIMIT 1"));
        return tasks.isEmpty() ? null : tasks.getFirst();
    }
}
