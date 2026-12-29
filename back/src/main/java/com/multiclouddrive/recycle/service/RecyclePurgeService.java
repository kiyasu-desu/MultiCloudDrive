package com.multiclouddrive.recycle.service;

import com.multiclouddrive.recycle.dto.RecyclePurgeRequest;
import com.multiclouddrive.recycle.dto.RecyclePurgeResponse;

/**
 * 虚拟回收站三阶段彻底物理销毁与一键清空服务接口
 */
public interface RecyclePurgeService {

    /**
     * 对指定顶层回收节点执行三阶段彻底物理销毁（仅在引用计数归零时删除底层物理对象）
     *
     * @param request 彻底销毁请求参数（{@code nodeIds} 强制 1～200 项）
     * @return 销毁节点数、删盘文件数、回退字节数与延期删盘告警数
     */
    RecyclePurgeResponse purge(RecyclePurgeRequest request);

    /**
     * 清空当前虚拟回收站全部顶层条目（回收站为空时幂等返回全零统计）
     *
     * @return 汇总后的销毁统计结果
     */
    RecyclePurgeResponse emptyRecycleBin();
}
