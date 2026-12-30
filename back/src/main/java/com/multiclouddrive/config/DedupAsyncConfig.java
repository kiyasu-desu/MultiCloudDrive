package com.multiclouddrive.config;

import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.util.concurrent.ThreadPoolExecutor;

/**
 * 跨源查重异步扫描线程池配置（显式命名有界 {@link ThreadPoolTaskExecutor}，禁用 {@code Executors}）
 */
@Configuration
@RequiredArgsConstructor
public class DedupAsyncConfig {

    /**
     * 查重扫描线程池 Spring Bean 名称
     */
    public static final String DEDUP_SCAN_TASK_EXECUTOR_BEAN = "dedupScanTaskExecutor";

    /**
     * 查重扫描工作线程名前缀
     */
    private static final String THREAD_NAME_PREFIX = "mcd-dedup-scan-";

    /**
     * 查重配置属性
     */
    private final DedupProperties dedupProperties;

    /**
     * 创建用于后台执行三级漏斗查重的显式命名有界线程池
     *
     * @return 有界查重扫描任务执行器
     */
    @Bean(name = DEDUP_SCAN_TASK_EXECUTOR_BEAN)
    public ThreadPoolTaskExecutor dedupScanTaskExecutor() {
        DedupProperties.Scan scan = dedupProperties.getScan();
        int corePoolSize = scan.getCorePoolSize();
        int maxPoolSize = Math.max(corePoolSize, scan.getMaxPoolSize());
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(corePoolSize);
        executor.setMaxPoolSize(maxPoolSize);
        executor.setQueueCapacity(scan.getQueueCapacity());
        executor.setThreadNamePrefix(THREAD_NAME_PREFIX);
        executor.setRejectedExecutionHandler(new ThreadPoolExecutor.AbortPolicy());
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(scan.getAwaitTerminationSeconds());
        executor.initialize();
        return executor;
    }
}
