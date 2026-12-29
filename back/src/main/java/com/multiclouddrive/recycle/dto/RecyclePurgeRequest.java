package com.multiclouddrive.recycle.dto;

import com.multiclouddrive.vfs.support.VfsPathSupport;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.List;

/**
 * 虚拟回收站彻底物理销毁请求对象（强制要求 {@code nodeIds} 非空，与清空回收站接口隔离）
 *
 * @param nodeIds 待彻底销毁的顶层回收节点主键 ID 列表（1～200 项）
 */
public record RecyclePurgeRequest(
    @NotEmpty(message = "待彻底销毁节点列表不能为空")
    @Size(max = MAX_BATCH_PURGE_SIZE, message = "单次批量彻底销毁节点数不能超过 200")
    List<
        @NotNull(message = "节点 ID 不能为空")
        @Min(value = VfsPathSupport.MIN_VALID_ID, message = "节点 ID 必须大于或等于 1")
            Long
        > nodeIds
) {

    /**
     * 单次批量彻底销毁允许的最大节点数量
     */
    public static final int MAX_BATCH_PURGE_SIZE = 200;
}
