package com.multiclouddrive.config;

import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.validation.ValidationAutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link CorsProperties} 配置绑定、来源归一化与校验测试
 */
class CorsPropertiesTest {

    /**
     * 测试上下文运行器，加载属性绑定与校验自动配置
     */
    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(ValidationAutoConfiguration.class))
            .withUserConfiguration(TestCorsPropertiesConfig.class);

    /**
     * 验证未显式配置时默认放行 5173 端口本地来源
     */
    @Test
    void shouldLoadDefaultCorsProperties() {
        contextRunner.run(context -> {
            assertThat(context).hasNotFailed();
            CorsProperties properties = context.getBean(CorsProperties.class);
            assertThat(properties.getFrontHost()).isEqualTo("127.0.0.1");
            assertThat(properties.getFrontPort()).isEqualTo(5173);
            assertThat(properties.getMaxAgeSeconds()).isEqualTo(3600L);
            assertThat(properties.resolveAllowedOrigins())
                    .containsExactly("http://localhost:5173", "http://127.0.0.1:5173");
        });
    }

    /**
     * 验证自定义前端主机、端口与逗号分隔附加来源正确归一化并去重
     */
    @Test
    void shouldBindCustomHostPortAndDeduplicateAllowedOrigins() {
        contextRunner
                .withPropertyValues(
                        "mcd.cors.front-host=192.168.1.20",
                        "mcd.cors.front-port=15173",
                        "mcd.cors.allowed-origins=http://demo.local:3000/, http://localhost:15173/, \"http://app.local:8080/\", ",
                        "mcd.cors.max-age-seconds=1800"
                )
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    CorsProperties properties = context.getBean(CorsProperties.class);
                    assertThat(properties.getMaxAgeSeconds()).isEqualTo(1800L);
                    assertThat(properties.resolveAllowedOrigins()).containsExactly(
                            "http://localhost:15173",
                            "http://127.0.0.1:15173",
                            "http://192.168.1.20:15173",
                            "http://demo.local:3000",
                            "http://app.local:8080"
                    );
                });
    }

    /**
     * 验证通配监听地址不生成非法来源、IPv6 回环正确加方括号、空列表正常绑定
     */
    @Test
    void shouldHandleWildcardHostsIpv6AndEmptyAllowedOrigins() {
        contextRunner
                .withPropertyValues(
                        "mcd.cors.front-host=0.0.0.0",
                        "mcd.cors.front-port=15173",
                        "mcd.cors.allowed-origins="
                )
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    CorsProperties properties = context.getBean(CorsProperties.class);
                    assertThat(properties.resolveAllowedOrigins())
                            .containsExactly("http://localhost:15173", "http://127.0.0.1:15173");
                });

        contextRunner
                .withPropertyValues(
                        "mcd.cors.front-host=::",
                        "mcd.cors.front-port=15173"
                )
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    CorsProperties properties = context.getBean(CorsProperties.class);
                    assertThat(properties.resolveAllowedOrigins())
                            .containsExactly("http://localhost:15173", "http://127.0.0.1:15173");
                });

        contextRunner
                .withPropertyValues(
                        "mcd.cors.front-host=::1",
                        "mcd.cors.front-port=15173"
                )
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    CorsProperties properties = context.getBean(CorsProperties.class);
                    assertThat(properties.resolveAllowedOrigins()).containsExactly(
                            "http://localhost:15173",
                            "http://127.0.0.1:15173",
                            "http://[::1]:15173"
                    );
                });
    }

    /**
     * 验证非法端口号与负预检缓存时间触发校验失败
     */
    @Test
    void shouldRejectInvalidPortAndNegativeMaxAge() {
        contextRunner
                .withPropertyValues("mcd.cors.front-port=0")
                .run(context -> assertThat(context).hasFailed());

        contextRunner
                .withPropertyValues("mcd.cors.front-port=70000")
                .run(context -> assertThat(context).hasFailed());

        contextRunner
                .withPropertyValues("mcd.cors.max-age-seconds=-1")
                .run(context -> assertThat(context).hasFailed());
    }

    /**
     * 仅用于启用 {@link CorsProperties} 绑定的测试配置类
     */
    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(CorsProperties.class)
    static class TestCorsPropertiesConfig {
    }
}
