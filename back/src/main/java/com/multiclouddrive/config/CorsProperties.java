package com.multiclouddrive.config;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * WebMVC 跨域来源与预检缓存配置属性
 */
@Data
@Validated
@ConfigurationProperties(prefix = "mcd.cors")
public class CorsProperties {

    /**
     * 默认前端监听主机地址
     */
    public static final String DEFAULT_FRONT_HOST = "127.0.0.1";

    /**
     * 默认前端开发服务端口
     */
    public static final int DEFAULT_FRONT_PORT = 5173;

    /**
     * 允许配置的最小 TCP 端口号
     */
    public static final int MIN_PORT = 1;

    /**
     * 允许配置的最大 TCP 端口号
     */
    public static final int MAX_PORT = 65535;

    /**
     * 最小 CORS 预检缓存秒数
     */
    public static final long MIN_MAX_AGE_SECONDS = 0L;

    /**
     * 默认 CORS 预检缓存时间（秒）
     */
    public static final long DEFAULT_MAX_AGE_SECONDS = 3600L;

    /**
     * HTTP 协议前缀
     */
    private static final String HTTP_SCHEME_PREFIX = "http://";

    /**
     * 本地回环主机名
     */
    private static final String LOCALHOST = "localhost";

    /**
     * 本地 IPv4 回环地址
     */
    private static final String LOOPBACK_IPV4 = "127.0.0.1";

    /**
     * IPv4 通配监听地址
     */
    private static final String WILDCARD_IPV4 = "0.0.0.0";

    /**
     * IPv6 通配监听地址
     */
    private static final String WILDCARD_IPV6 = "::";

    /**
     * URL 末尾斜杠字符
     */
    private static final char TRAILING_SLASH = '/';

    /**
     * 双引号字符
     */
    private static final char DOUBLE_QUOTE = '"';

    /**
     * 单引号字符
     */
    private static final char SINGLE_QUOTE = '\'';

    /**
     * 端口或 IPv6 分隔符冒号
     */
    private static final String COLON = ":";

    /**
     * IPv6 左方括号
     */
    private static final String IPV6_PREFIX = "[";

    /**
     * IPv6 右方括号
     */
    private static final String IPV6_SUFFIX = "]";

    /**
     * 带成对引号包裹的字符串最小长度
     */
    private static final int MIN_QUOTED_LENGTH = 2;

    /**
     * 允许来源集合默认初始容量
     */
    private static final int INITIAL_ORIGIN_CAPACITY = 4;

    /**
     * 前端开发服务监听主机地址（与根目录 {@code .env} 中 {@code MCD_FRONT_HOST} 对齐）
     */
    private String frontHost = DEFAULT_FRONT_HOST;

    /**
     * 前端开发服务监听端口（与根目录 {@code .env} 中 {@code MCD_FRONT_PORT} 对齐）
     */
    @NotNull(message = "前端开发端口不能为空")
    @Min(value = MIN_PORT, message = "前端开发端口不能小于 1")
    @Max(value = MAX_PORT, message = "前端开发端口不能大于 65535")
    private Integer frontPort = DEFAULT_FRONT_PORT;

    /**
     * 额外显式放行的跨域 Origin 列表（逗号分隔或 YAML 列表）
     */
    private List<String> allowedOrigins = new ArrayList<>();

    /**
     * CORS 预检请求（OPTIONS）结果缓存秒数
     */
    @NotNull(message = "CORS 预检缓存时间不能为空")
    @Min(value = MIN_MAX_AGE_SECONDS, message = "CORS 预检缓存时间不能小于 0")
    private Long maxAgeSeconds = DEFAULT_MAX_AGE_SECONDS;

    /**
     * 汇总并归一化最终生效的允许来源列表（自动包含 {@code localhost} 与 {@code 127.0.0.1} 对应前端端口）
     *
     * @return 去重且保持声明顺序的不可变 Origin 列表
     */
    public List<String> resolveAllowedOrigins() {
        int extraSize = allowedOrigins != null ? allowedOrigins.size() : 0;
        Set<String> resolved = new LinkedHashSet<>(INITIAL_ORIGIN_CAPACITY + extraSize);
        if (frontPort != null) {
            resolved.add(HTTP_SCHEME_PREFIX + LOCALHOST + COLON + frontPort);
            resolved.add(HTTP_SCHEME_PREFIX + LOOPBACK_IPV4 + COLON + frontPort);
            String normalizedHost = normalizeConfiguredHost(frontHost);
            if (normalizedHost != null) {
                resolved.add(HTTP_SCHEME_PREFIX + normalizedHost + COLON + frontPort);
            }
        }
        if (allowedOrigins != null) {
            for (String rawOrigin : allowedOrigins) {
                String normalizedOrigin = normalizeOrigin(rawOrigin);
                if (!normalizedOrigin.isEmpty()) {
                    resolved.add(normalizedOrigin);
                }
            }
        }
        return List.copyOf(resolved);
    }

    private String normalizeConfiguredHost(String rawHost) {
        if (rawHost == null) {
            return null;
        }
        String cleaned = stripSymmetricQuotes(rawHost.trim());
        if (cleaned.isEmpty()) {
            return null;
        }
        String lower = cleaned.toLowerCase(Locale.ROOT);
        boolean wildcardOrLoopback = WILDCARD_IPV4.equals(lower)
            || WILDCARD_IPV6.equals(lower)
            || LOCALHOST.equals(lower)
            || LOOPBACK_IPV4.equals(lower);
        if (wildcardOrLoopback) {
            return null;
        }
        if (cleaned.contains(COLON) && !cleaned.startsWith(IPV6_PREFIX)) {
            return IPV6_PREFIX + cleaned + IPV6_SUFFIX;
        }
        return cleaned;
    }

    private String normalizeOrigin(String rawOrigin) {
        if (rawOrigin == null) {
            return "";
        }
        String cleaned = stripSymmetricQuotes(rawOrigin.trim());
        int end = cleaned.length();
        while (end > 0 && cleaned.charAt(end - 1) == TRAILING_SLASH) {
            end--;
        }
        return cleaned.substring(0, end);
    }

    private String stripSymmetricQuotes(String value) {
        if (value.length() < MIN_QUOTED_LENGTH) {
            return value;
        }
        char first = value.charAt(0);
        char last = value.charAt(value.length() - 1);
        boolean doubleQuoted = first == DOUBLE_QUOTE && last == DOUBLE_QUOTE;
        boolean singleQuoted = first == SINGLE_QUOTE && last == SINGLE_QUOTE;
        if (doubleQuoted || singleQuoted) {
            return value.substring(1, value.length() - 1).trim();
        }
        return value;
    }
}
