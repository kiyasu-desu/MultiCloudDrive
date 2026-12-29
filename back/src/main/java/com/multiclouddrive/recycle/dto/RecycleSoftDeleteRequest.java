package com.multiclouddrive.recycle.dto;

import com.multiclouddrive.vfs.support.VfsPathSupport;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.List;

/**
 * 虚拟节点批量软删除请求对象
 *
 * @param nodeIds 待移入虚拟回收站的虚拟节点主键 ID 列表（不可为空，单次 1～200 项）
 */
public record RecycleSoftDeleteRequest(
    @NotEmpty(message = "待删除节点列表不能为空")
    @Size(max = MAX_BATCH_DELETE_SIZE, message = "单次批量软删除节点数不能超过 200")
    List<
        @NotNull(message = "节点 ID 不能为空")
        @Min(value = VfsPathSupport.MIN_VALID_ID, message = "节点 ID 必须大于或等于 1")
            Long
        > nodeIds
) {

    /**
     * 单次批量软删除允许的最大节点数量
     */
    public static final int MAX_BATCH_DELETE_SIZE = 200;
}
