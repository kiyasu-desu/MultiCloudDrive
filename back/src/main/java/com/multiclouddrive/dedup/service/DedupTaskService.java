package com.multiclouddrive.dedup.service;

import com.multiclouddrive.dedup.dto.DedupScanRequest;
import com.multiclouddrive.dedup.dto.DedupTaskResponse;

import java.util.List;

/**
 * 跨源查重异步任务调度、并发互斥校验、启动自愈与任务查询服务
 */
public interface DedupTaskService {

    /**
     * 校验范围并异步触发一次跨源或单源三级漏斗查重任务（单任务互斥）
     *
     * @param request 可选扫描范围参数（为空表示全库跨源扫描）
     * @return 已落库处于 {@code RUNNING} 状态的任务响应
     */
    DedupTaskResponse triggerScan(DedupScanRequest request);

    /**
     * 按开始时间与主键倒序查询最近的查重任务列表
     *
     * @param limit 可选返回条数上限（缺省 10，合法范围 1～50）
     * @return 脱敏后的查重任务响应列表
     */
    List<DedupTaskResponse> listRecentTasks(Integer limit);

    /**
     * 查询指定查重任务的实时状态与漏斗统计详情
     *
     * @param taskId 查重任务主键 ID
     * @return 脱敏后的任务响应
     */
    DedupTaskResponse getTask(Long taskId);

    /**
     * 收敛历史异常中断遗留的 {@code RUNNING} 僵尸查重任务为 {@code FAILED}
     *
     * @return 本次自愈收敛的任务数量
     */
    int recoverStaleRunningTasks();
}
