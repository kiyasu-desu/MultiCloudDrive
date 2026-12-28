package com.multiclouddrive.vfs.dto;

import java.util.Objects;

/**
 * 文件上传成功后的脱敏响应对象，不含底层凭证与物理对象键
 *
 * @param node       新创建的虚拟文件节点脱敏视图
 * @param routeScore 本次写入目标存储源的综合路由评分（范围 {@code [0.0, 1.0]}）
 * @param autoRouted 是否由智能路由自动选盘（{@code false} 表示用户显式指定）
 */
public record VfsUploadResponse(
    VfsNodeResponse node,
    double routeScore,
    Boolean autoRouted
) {

    /**
     * 紧凑构造器，校验核心字段非空
     */
    public VfsUploadResponse {
        Objects.requireNonNull(node, "node must not be null");
        Objects.requireNonNull(autoRouted, "autoRouted must not be null");
    }
}
