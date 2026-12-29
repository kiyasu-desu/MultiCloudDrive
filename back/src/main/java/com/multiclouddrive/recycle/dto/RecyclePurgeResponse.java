package com.multiclouddrive.recycle.dto;

/**
 * 虚拟回收站彻底物理销毁与清空回收站响应对象
 *
 * @param purgedNodeCount             标记为 {@code PURGED} 终态的虚拟节点总数（含目录与级联后代）
 * @param deletedPhysicalFileCount    已成功完成物理删盘并清理元数据的文件对象数
 * @param reclaimedBytes              已成功回退的存储源已用容量字节数
 * @param deferredPhysicalDeleteCount 因外部存储异常未能立即物理删盘而暂留 {@code ref_count = 0} 记录的对象数
 */
public record RecyclePurgeResponse(
    int purgedNodeCount,
    int deletedPhysicalFileCount,
    long reclaimedBytes,
    int deferredPhysicalDeleteCount
) {

    /**
     * 构建全零统计响应（如回收站为空时的幂等返回）
     *
     * @return 全零销毁响应对象
     */
    public static RecyclePurgeResponse empty() {
        return new RecyclePurgeResponse(0, 0, 0L, 0);
    }
}
