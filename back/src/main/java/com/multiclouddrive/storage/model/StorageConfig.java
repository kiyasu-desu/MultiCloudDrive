package com.multiclouddrive.storage.model;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.extern.jackson.Jacksonized;

/**
 * 异构存储源运行时不可变配置值对象
 * <br>
 * 覆盖 Local、S3/MinIO 与 WebDAV 所需参数，{@link #toString()} 自动脱敏敏感凭据
 */
@Getter
@Builder(toBuilder = true)
@Jacksonized
@EqualsAndHashCode
@JsonInclude(JsonInclude.Include.NON_NULL)
public final class StorageConfig {

    /**
     * 敏感字段脱敏占位符
     */
    private static final String MASKED_SECRET = "******";

    /**
     * AccessKey 部分脱敏时首尾各保留的可见字符数
     */
    private static final int ACCESS_KEY_VISIBLE_EDGE_CHARS = 2;

    /**
     * AccessKey 启用部分脱敏的最小长度
     */
    private static final int ACCESS_KEY_MIN_PARTIAL_MASK_LENGTH = 6;

    /**
     * AccessKey 中间掩码文本
     */
    private static final String ACCESS_KEY_MASK_MIDDLE = "****";

    /**
     * URI 协议与权威段分隔符
     */
    private static final String SCHEME_AUTHORITY_SEPARATOR = "://";

    /**
     * URI 内嵌用户信息与主机分隔符
     */
    private static final char USER_INFO_SEPARATOR = '@';

    /**
     * URI 路径起始分隔符
     */
    private static final char PATH_SEPARATOR = '/';

    /**
     * URI 查询参数起始分隔符
     */
    private static final char QUERY_SEPARATOR = '?';

    /**
     * URI 片段起始分隔符
     */
    private static final char FRAGMENT_SEPARATOR = '#';

    /**
     * 存储源数据库主键 ID，未落库预检时可为 {@code null}
     */
    private final Long sourceId;

    /**
     * 存储源驱动类型
     */
    private final StorageType sourceType;

    /**
     * 基准挂载根路径或对象前缀
     */
    private final String basePath;

    /**
     * 可选逻辑配额上限（字节），供未上报总容量的存储源使用
     */
    private final Long quotaBytes;

    /**
     * 远端服务端点 URL
     */
    private final String endpoint;

    /**
     * 对象存储区域标识
     */
    private final String region;

    /**
     * 对象存储桶名称
     */
    private final String bucket;

    /**
     * 对象存储访问键 AccessKey
     */
    private final String accessKey;

    /**
     * 对象存储密钥 SecretKey
     */
    private final String secretKey;

    /**
     * 对象存储是否启用 Path-Style 访问模式
     */
    private final Boolean pathStyleAccess;

    /**
     * WebDAV 认证用户名
     */
    private final String username;

    /**
     * WebDAV 认证密码
     */
    private final String password;

    /**
     * 生成敏感凭据脱敏后的配置副本，可用于接口展示或诊断输出
     *
     * @return 脱敏后的 {@link StorageConfig} 副本
     */
    public StorageConfig maskedCopy() {
        return toBuilder()
                .endpoint(maskEndpoint(endpoint))
                .accessKey(maskAccessKey(accessKey))
                .secretKey(secretKey != null ? MASKED_SECRET : null)
                .password(password != null ? MASKED_SECRET : null)
                .build();
    }

    /**
     * 返回不包含明文密钥或密码的调试文本
     *
     * @return 脱敏后的配置摘要字符串
     */
    @Override
    public String toString() {
        return "StorageConfig{"
                + "sourceId=" + sourceId
                + ", sourceType=" + sourceType
                + ", basePath='" + basePath + '\''
                + ", quotaBytes=" + quotaBytes
                + ", endpoint='" + maskEndpoint(endpoint) + '\''
                + ", region='" + region + '\''
                + ", bucket='" + bucket + '\''
                + ", accessKey='" + maskAccessKey(accessKey) + '\''
                + ", secretKey='" + (secretKey != null ? MASKED_SECRET : null) + '\''
                + ", pathStyleAccess=" + pathStyleAccess
                + ", username='" + username + '\''
                + ", password='" + (password != null ? MASKED_SECRET : null) + '\''
                + '}';
    }

    /**
     * 脱敏端点 URI 权威段中可能内嵌的认证信息（兼容包含空格或 {@code @} 的非标准密码）
     *
     * @param rawEndpoint 原始端点地址
     * @return 脱敏后的端点地址
     */
    private static String maskEndpoint(String rawEndpoint) {
        if (rawEndpoint == null || rawEndpoint.isBlank()) {
            return rawEndpoint;
        }
        int schemeSep = rawEndpoint.indexOf(SCHEME_AUTHORITY_SEPARATOR);
        if (schemeSep < 0) {
            return rawEndpoint;
        }
        int authorityStart = schemeSep + SCHEME_AUTHORITY_SEPARATOR.length();
        int authorityEnd = rawEndpoint.length();
        for (int i = authorityStart; i < rawEndpoint.length(); i++) {
            char ch = rawEndpoint.charAt(i);
            if (ch == PATH_SEPARATOR || ch == QUERY_SEPARATOR || ch == FRAGMENT_SEPARATOR) {
                authorityEnd = i;
                break;
            }
        }
        if (authorityEnd <= authorityStart) {
            return rawEndpoint;
        }
        int atIndex = rawEndpoint.lastIndexOf(USER_INFO_SEPARATOR, authorityEnd - 1);
        if (atIndex < authorityStart) {
            return rawEndpoint;
        }
        return rawEndpoint.substring(0, authorityStart) + MASKED_SECRET + rawEndpoint.substring(atIndex);
    }

    private static String maskAccessKey(String rawAccessKey) {
        if (rawAccessKey == null) {
            return null;
        }
        if (rawAccessKey.length() < ACCESS_KEY_MIN_PARTIAL_MASK_LENGTH) {
            return MASKED_SECRET;
        }
        String prefix = rawAccessKey.substring(0, ACCESS_KEY_VISIBLE_EDGE_CHARS);
        String suffix = rawAccessKey.substring(rawAccessKey.length() - ACCESS_KEY_VISIBLE_EDGE_CHARS);
        return prefix + ACCESS_KEY_MASK_MIDDLE + suffix;
    }
}
