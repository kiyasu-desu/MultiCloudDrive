package com.multiclouddrive.source.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.jetbrains.annotations.NotNull;

/**
 * 新增或更新异构存储源请求参数，{@link #toString()} 自动脱敏敏感凭据
 *
 * @param name            存储源展示名称
 * @param sourceType      存储源类型编码（新增必填，更新时可选但不可变更）
 * @param basePath        基准挂载目录或对象前缀
 * @param priorityWeight  写入路由优先级权重（1～100）
 * @param quotaBytes      可选逻辑配额上限（字节）
 * @param endpoint        远端服务端点 URL
 * @param region          对象存储区域标识
 * @param bucket          对象存储桶名称
 * @param accessKey       对象存储访问键
 * @param secretKey       对象存储访问密钥
 * @param pathStyleAccess 是否启用 Path-Style 访问模式
 * @param username        WebDAV 认证用户名
 * @param password        WebDAV 认证密码
 */
public record StorageSourceSaveRequest(
    @NotBlank(message = "存储源名称不能为空")
    @Size(max = 64, message = "存储源名称长度不能超过 64 个字符")
    String name,
    String sourceType,
    @Size(max = 512, message = "基准路径长度不能超过 512 个字符")
    String basePath,
    @Min(value = 1, message = "优先级权重不能小于 1")
    @Max(value = 100, message = "优先级权重不能大于 100")
    Integer priorityWeight,
    @Min(value = 0, message = "逻辑配额不能小于 0")
    Long quotaBytes,
    String endpoint,
    String region,
    String bucket,
    String accessKey,
    String secretKey,
    Boolean pathStyleAccess,
    String username,
    String password
) {
    /**
     * 敏感字段脱敏占位符
     */
    private static final String MASKED_VALUE = "******";

    @NotNull
    @Override
    public String toString() {
        String safeEndpoint = endpoint == null ? null : (endpoint.contains("@") ? MASKED_VALUE : endpoint);
        return "StorageSourceSaveRequest{name='" + name + "', sourceType='" + sourceType
            + "', basePath='" + basePath + "', priorityWeight=" + priorityWeight
            + ", quotaBytes=" + quotaBytes + ", endpoint='" + safeEndpoint
            + "', region='" + region + "', bucket='" + bucket
            + "', accessKey='" + (accessKey != null ? MASKED_VALUE : null)
            + "', secretKey='" + (secretKey != null ? MASKED_VALUE : null)
            + "', pathStyleAccess=" + pathStyleAccess + ", username='" + username
            + "', password='" + (password != null ? MASKED_VALUE : null) + "'}";
    }
}
