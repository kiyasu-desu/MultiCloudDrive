package com.multiclouddrive.config;

import lombok.RequiredArgsConstructor;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * WebMVC 跨域与基础路由配置，允许来源由 {@link CorsProperties} 动态配置化
 */
@Configuration
@RequiredArgsConstructor
@EnableConfigurationProperties(CorsProperties.class)
public class WebMvcConfig implements WebMvcConfigurer {

    /**
     * 启用 CORS 规则的接口路径模式
     */
    private static final String API_PATH_PATTERN = "/api/**";

    /**
     * 允许的 HTTP 请求方法
     */
    private static final String[] ALLOWED_METHODS = {"GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"};

    /**
     * 允许的请求头
     */
    private static final String[] ALLOWED_HEADERS = {"Content-Type", "Range", "Accept", "Authorization"};

    /**
     * 允许浏览器读取的响应头
     */
    private static final String[] EXPOSED_HEADERS = {"Content-Range", "Accept-Ranges", "Content-Disposition"};

    /**
     * 跨域配置属性
     */
    private final CorsProperties corsProperties;

    @Override
    public void addCorsMappings(CorsRegistry registry) {
        String[] allowedOrigins = corsProperties.resolveAllowedOrigins().toArray(String[]::new);
        registry.addMapping(API_PATH_PATTERN)
            .allowedOrigins(allowedOrigins)
            .allowedMethods(ALLOWED_METHODS)
            .allowedHeaders(ALLOWED_HEADERS)
            .exposedHeaders(EXPOSED_HEADERS)
            .allowCredentials(true)
            .maxAge(corsProperties.getMaxAgeSeconds());
    }
}
