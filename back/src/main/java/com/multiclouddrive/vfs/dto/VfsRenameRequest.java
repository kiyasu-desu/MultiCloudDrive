package com.multiclouddrive.vfs.dto;

import com.multiclouddrive.vfs.support.VfsPathSupport;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * 逻辑虚拟节点重命名请求对象
 *
 * @param nodeId  待重命名的虚拟节点主键 ID
 * @param newName 新节点名称
 */
public record VfsRenameRequest(
    @NotNull(message = "虚拟节点 ID 不能为空")
    @Min(value = VfsPathSupport.MIN_VALID_ID, message = "虚拟节点 ID 必须大于或等于 1")
    Long nodeId,

    @NotBlank(message = "新名称不能为空")
    @Size(max = VfsPathSupport.MAX_NODE_NAME_LENGTH, message = "新名称长度不能超过 255 个字符")
    String newName
) {
}
