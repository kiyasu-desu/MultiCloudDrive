package com.multiclouddrive.vfs.dto;

import com.multiclouddrive.vfs.support.VfsPathSupport;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * 新建逻辑虚拟目录请求对象
 *
 * @param parentId 父目录节点 ID，为空时默认 {@code 0}（逻辑根目录）
 * @param name     新目录名称
 */
public record VfsMkdirRequest(
    @Min(value = VfsPathSupport.ROOT_PARENT_ID, message = "父目录 ID 不能小于 0")
    Long parentId,

    @NotBlank(message = "目录名称不能为空")
    @Size(max = VfsPathSupport.MAX_NODE_NAME_LENGTH, message = "目录名称长度不能超过 255 个字符")
    String name
) {

    /**
     * 获取生效的父目录节点 ID（未指定时默认逻辑根目录 {@code 0}）
     *
     * @return 父目录节点 ID
     */
    public long effectiveParentId() {
        return parentId != null ? parentId : VfsPathSupport.ROOT_PARENT_ID;
    }
}
