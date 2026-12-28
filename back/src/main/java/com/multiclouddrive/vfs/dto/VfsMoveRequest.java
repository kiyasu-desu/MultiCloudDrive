package com.multiclouddrive.vfs.dto;

import com.multiclouddrive.vfs.support.VfsPathSupport;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.List;

/**
 * 逻辑虚拟节点批量移动请求对象
 *
 * @param nodeIds        待移动的虚拟节点主键 ID 列表（不可为空）
 * @param targetParentId 目标父目录节点 ID（{@code 0} 表示逻辑根目录）
 */
public record VfsMoveRequest(
    @NotEmpty(message = "待移动节点列表不能为空")
    @Size(max = MAX_BATCH_MOVE_SIZE, message = "单次批量移动节点数不能超过 200")
    List<
        @NotNull(message = "节点 ID 不能为空")
        @Min(value = VfsPathSupport.MIN_VALID_ID, message = "节点 ID 必须大于或等于 1")
            Long
        > nodeIds,

    @NotNull(message = "目标父目录 ID 不能为空")
    @Min(value = VfsPathSupport.ROOT_PARENT_ID, message = "目标父目录 ID 不能小于 0")
    Long targetParentId
) {

    /**
     * 单次批量移动允许的最大节点数量
     */
    public static final int MAX_BATCH_MOVE_SIZE = 200;
}
