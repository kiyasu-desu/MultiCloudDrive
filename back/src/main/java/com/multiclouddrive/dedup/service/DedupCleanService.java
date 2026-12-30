package com.multiclouddrive.dedup.service;

import com.multiclouddrive.dedup.dto.DedupCleanRequest;
import com.multiclouddrive.dedup.dto.DedupCleanResponse;

/**
 * 重复文件冗余副本安全清洗服务
 */
public interface DedupCleanService {

    /**
     * 校验防整组全删后将指定冗余副本软删除移入虚拟回收站，写入 {@code DEDUP_CLEAN} 操作快照并更新成员处置状态
     *
     * @param request 批量清理请求参数（1～200 项，须属同一查重任务）
     * @return 含快照批次号、清理数量与预计释放字节数的脱敏响应
     */
    DedupCleanResponse cleanItems(DedupCleanRequest request);
}
