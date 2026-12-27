package com.multiclouddrive.config;

import com.multiclouddrive.source.service.StorageHealthService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.SchedulingConfigurer;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.scheduling.config.FixedDelayTask;
import org.springframework.scheduling.config.ScheduledTaskRegistrar;

import java.time.Duration;

/**
 * 存储源周期性健康探活定时调度配置
 *
 * <p>显式构造命名的 {@link ThreadPoolTaskScheduler}，避免使用默认单线程调度器或 {@code Executors}；
 * 可通过 {@code mcd.source.probe.enabled=false} 关闭定时巡检
 */
@Slf4j
@Configuration
@EnableScheduling
@ConditionalOnProperty(prefix = "mcd.source.probe", name = "enabled", havingValue = "true", matchIfMissing = true)
@RequiredArgsConstructor
public class StorageHealthSchedulingConfig implements SchedulingConfigurer {

    /**
     * 定时探活调度线程名前缀
     */
    private static final String SCHEDULER_THREAD_NAME_PREFIX = "mcd-source-probe-";

    /**
     * 停机时等待在途探活任务完成的最大秒数
     */
    private static final int AWAIT_TERMINATION_SECONDS = 10;

    /**
     * 探活调度配置属性
     */
    private final SourceProbeProperties sourceProbeProperties;

    /**
     * 存储源健康探活服务
     */
    private final StorageHealthService storageHealthService;

    /**
     * 创建显式命名的存储源探活定时调度线程池
     *
     * @return 定时任务调度器
     */
    @Bean
    public ThreadPoolTaskScheduler sourceProbeTaskScheduler() {
        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(sourceProbeProperties.getPoolSize());
        scheduler.setThreadNamePrefix(SCHEDULER_THREAD_NAME_PREFIX);
        scheduler.setWaitForTasksToCompleteOnShutdown(true);
        scheduler.setAwaitTerminationSeconds(AWAIT_TERMINATION_SECONDS);
        return scheduler;
    }

    @Override
    public void configureTasks(ScheduledTaskRegistrar taskRegistrar) {
        taskRegistrar.setTaskScheduler(sourceProbeTaskScheduler());
        taskRegistrar.addFixedDelayTask(new FixedDelayTask(
            this::scheduledProbeAll,
            Duration.ofMillis(sourceProbeProperties.getIntervalMs()),
            Duration.ofMillis(sourceProbeProperties.getInitialDelayMs())
        ));
    }

    /**
     * 周期性巡检全部非停用状态的存储源
     */
    public void scheduledProbeAll() {
        try {
            int count = storageHealthService.probeAllEnabledSources();
            if (count > 0) {
                log.debug("定时存储源健康巡检完成: count={}", count);
            }
        } catch (RuntimeException ex) {
            log.warn("定时存储源健康巡检异常: errorType={}", ex.getClass().getSimpleName());
        }
    }
}
