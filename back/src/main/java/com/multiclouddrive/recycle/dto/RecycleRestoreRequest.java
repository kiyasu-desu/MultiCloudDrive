package com.multiclouddrive.recycle.dto;

import com.multiclouddrive.vfs.support.VfsPathSupport;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.List;

/**
 * 虚拟回收站批量还原请求对象
 *
 * @param nodeIds        待还原的顶层回收节点主键 ID 列表（1～200 项）
 * @param targetParentId 可选目标父目录 ID（为空时优先还原至原父目录并在失效时回退根目录 {@code 0}；
 *                       指定时统一还原至该活跃目录）
 */
public record RecycleRestoreRequest(
    @NotEmpty(message = "待还原节点列表不能为空")
    @Size(max = MAX_BATCH_RESTORE_SIZE, message = "单次批量还原节点数不能超过 200")
    List<
        @NotNull(message = "节点 ID 不能为空")
        @Min(value = VfsPathSupport.MIN_VALID_ID, message = "节点 ID 必须大于或等于 1")
            Long
        > nodeIds,

    @Min(value = VfsPathSupport.ROOT_PARENT_ID, message = "目标父目录 ID 不能小于 0")
    Long targetParentId
) {

    /**
     * 单次批量还原允许的最大节点数量
     */
    public static final int MAX_BATCH_RESTORE_SIZE = 200;
}
