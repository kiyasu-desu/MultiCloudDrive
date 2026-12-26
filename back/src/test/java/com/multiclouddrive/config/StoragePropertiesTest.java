package com.multiclouddrive.config;

import com.github.sardine.Sardine;
import com.github.sardine.impl.SardineImpl;
import io.minio.MinioClient;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.validation.ValidationAutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link StorageProperties} 配置绑定、校验与存储客户端依赖测试
 */
class StoragePropertiesTest {

    /**
     * 默认流式传输缓冲区大小（字节）
     */
    private static final int EXPECTED_DEFAULT_BUFFER_SIZE_BYTES = 65_536;

    /**
     * 默认连接超时时间（毫秒）
     */
    private static final int EXPECTED_DEFAULT_CONNECT_TIMEOUT_MS = 5_000;

    /**
     * 默认读取超时时间（毫秒）
     */
    private static final int EXPECTED_DEFAULT_READ_TIMEOUT_MS = 15_000;

    /**
     * 默认写入超时时间（毫秒）
     */
    private static final int EXPECTED_DEFAULT_WRITE_TIMEOUT_MS = 30_000;

    /**
     * 默认探活降级延迟阈值（毫秒）
     */
    private static final int EXPECTED_DEFAULT_DEGRADED_LATENCY_MS = 1_500;

    /**
     * 测试上下文运行器，加载属性绑定与校验自动配置
     */
    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(ValidationAutoConfiguration.class))
            .withUserConfiguration(TestStoragePropertiesConfig.class);

    /**
     * 验证未显式配置时可正确加载存储基础属性默认值
     */
    @Test
    void shouldLoadDefaultStorageProperties() {
        contextRunner.run(context -> {
            assertThat(context).hasNotFailed();
            StorageProperties properties = context.getBean(StorageProperties.class);
            assertThat(properties.getBufferSizeBytes()).isEqualTo(EXPECTED_DEFAULT_BUFFER_SIZE_BYTES);
            assertThat(properties.getConnectTimeoutMs()).isEqualTo(EXPECTED_DEFAULT_CONNECT_TIMEOUT_MS);
            assertThat(properties.getReadTimeoutMs()).isEqualTo(EXPECTED_DEFAULT_READ_TIMEOUT_MS);
            assertThat(properties.getWriteTimeoutMs()).isEqualTo(EXPECTED_DEFAULT_WRITE_TIMEOUT_MS);
            assertThat(properties.getDegradedLatencyThresholdMs()).isEqualTo(EXPECTED_DEFAULT_DEGRADED_LATENCY_MS);
        });
    }

    /**
     * 验证自定义 mcd.storage.* 属性可正确绑定到配置对象
     */
    @Test
    void shouldBindCustomStorageProperties() {
        contextRunner
                .withPropertyValues(
                        "mcd.storage.buffer-size-bytes=131072",
                        "mcd.storage.connect-timeout-ms=3000",
                        "mcd.storage.read-timeout-ms=10000",
                        "mcd.storage.write-timeout-ms=20000",
                        "mcd.storage.degraded-latency-threshold-ms=800"
                )
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    StorageProperties properties = context.getBean(StorageProperties.class);
                    assertThat(properties.getBufferSizeBytes()).isEqualTo(131_072);
                    assertThat(properties.getConnectTimeoutMs()).isEqualTo(3_000);
                    assertThat(properties.getReadTimeoutMs()).isEqualTo(10_000);
                    assertThat(properties.getWriteTimeoutMs()).isEqualTo(20_000);
                    assertThat(properties.getDegradedLatencyThresholdMs()).isEqualTo(800);
                });
    }

    /**
     * 验证缓冲区大小或连接超时低于允许下限时触发校验失败
     */
    @Test
    void shouldRejectInvalidStorageProperties() {
        contextRunner
                .withPropertyValues("mcd.storage.buffer-size-bytes=1024")
                .run(context -> assertThat(context).hasFailed());

        contextRunner
                .withPropertyValues("mcd.storage.connect-timeout-ms=50")
                .run(context -> assertThat(context).hasFailed());
    }

    /**
     * 验证 MinIO 与 Sardine 核心客户端类在 Java 21 测试类路径下可正常加载
     */
    @Test
    void shouldLoadMinioAndSardineClientClasses() {
        assertThat(MinioClient.class).isNotNull();
        assertThat(Sardine.class).isNotNull();
        assertThat(SardineImpl.class).isNotNull();
    }

    /**
     * 仅用于启用 {@link StorageProperties} 绑定的测试配置类
     */
    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(StorageProperties.class)
    static class TestStoragePropertiesConfig {
    }
}
