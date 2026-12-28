package com.multiclouddrive.config;

import lombok.RequiredArgsConstructor;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.web.servlet.config.annotation.AsyncSupportConfigurer;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.util.concurrent.ThreadPoolExecutor;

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
     * 流式下载与预览异步线程池线程名前缀
     */
    private static final String STREAM_THREAD_NAME_PREFIX = "mcd-vfs-stream-";

    /**
     * 流式传输异步线程池核心线程数
     */
    private static final int STREAM_CORE_POOL_SIZE = 4;

    /**
     * 流式传输异步线程池最大线程数
     */
    private static final int STREAM_MAX_POOL_SIZE = 16;

    /**
     * 流式传输异步线程池有界队列容量
     */
    private static final int STREAM_QUEUE_CAPACITY = 64;

    /**
     * 流式传输异步线程池空闲线程存活秒数
     */
    private static final int STREAM_KEEP_ALIVE_SECONDS = 60;

    /**
     * 优雅停机等待在途流式任务结束的最大秒数
     */
    private static final int STREAM_AWAIT_TERMINATION_SECONDS = 15;

    /**
     * 流式异步响应超时时间（30 分钟，适配大文件下载与长视频预览）
     */
    private static final long ASYNC_STREAM_TIMEOUT_MS = 30L * 60L * 1000L;

    /**
     * 跨域配置属性
     */
    private final CorsProperties corsProperties;

    /**
     * 创建用于 {@code StreamingResponseBody} 的显式命名异步线程池（禁用 {@code Executors}）
     *
     * @return 有界流式传输任务执行器
     */
    @Bean(name = "vfsStreamTaskExecutor")
    public ThreadPoolTaskExecutor vfsStreamTaskExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(STREAM_CORE_POOL_SIZE);
        executor.setMaxPoolSize(STREAM_MAX_POOL_SIZE);
        executor.setQueueCapacity(STREAM_QUEUE_CAPACITY);
        executor.setKeepAliveSeconds(STREAM_KEEP_ALIVE_SECONDS);
        executor.setThreadNamePrefix(STREAM_THREAD_NAME_PREFIX);
        executor.setRejectedExecutionHandler(new ThreadPoolExecutor.AbortPolicy());
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(STREAM_AWAIT_TERMINATION_SECONDS);
        executor.initialize();
        return executor;
    }

    /**
     * 配置流式异步响应的自定义线程池与大文件超时时间
     *
     * @param configurer Spring MVC 异步支持配置器
     */
    @Override
    public void configureAsyncSupport(AsyncSupportConfigurer configurer) {
        configurer.setTaskExecutor(vfsStreamTaskExecutor());
        configurer.setDefaultTimeout(ASYNC_STREAM_TIMEOUT_MS);
    }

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
