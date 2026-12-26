package com.multiclouddrive.storage.integration;

import com.multiclouddrive.config.StorageProperties;
import com.multiclouddrive.storage.adapter.WebDavStorageAdapter;
import com.multiclouddrive.storage.model.RemoteEntry;
import com.multiclouddrive.storage.model.StorageConfig;
import com.multiclouddrive.storage.model.StorageProbeResult;
import com.multiclouddrive.storage.model.StorageType;
import lombok.extern.slf4j.Slf4j;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link WebDavStorageAdapter} 可选真实 OpenList WebDAV 容器联调测试
 * <br>
 * 默认离线测试不会执行；启动 {@code docker compose --profile test-storage up -d}
 * 并在 OpenList 挂载可写存储目录后，可通过 {@code -Dmcd.integration.storage=true}
 * 与 {@code mcd.it.webdav.*} 参数（或 .env）开启验证
 */
@Slf4j
@Tag("integration")
@EnabledIfSystemProperty(named = "mcd.integration.storage", matches = "true")
class WebDavStorageAdapterIntegrationTest {

    /**
     * 默认测试 OpenList WebDAV 端点前缀
     */
    private static final String DEFAULT_ENDPOINT_PREFIX = "http://localhost:";

    /**
     * 默认 OpenList 端口
     */
    private static final String DEFAULT_OPENLIST_PORT = "5244";

    /**
     * 默认 WebDAV 挂载后缀
     */
    private static final String DEFAULT_DAV_PATH = "/dav";

    /**
     * 联调测试基准路径
     */
    private static final String IT_BASE_PATH = "/it-suite";

    /**
     * 联调测试使用的虚拟存储源 ID
     */
    private static final long IT_SOURCE_ID = 998L;

    /**
     * Range 分片验证起始偏移
     */
    private static final long RANGE_START = 6L;

    /**
     * Range 分片验证结束偏移
     */
    private static final long RANGE_END = 10L;

    /**
     * 验证真实 OpenList WebDAV 的探活、上传、整读、分片读、列举与删除闭环
     *
     * @throws Exception 远端操作失败时抛出
     */
    @Test
    void shouldCompleteFullLifecycleAgainstOpenListWebDav() throws Exception {
        String endpoint = resolveEndpoint();
        String basePath = DotEnvTestSupport.resolve("mcd.it.webdav.basePath", "MCD_IT_WEBDAV_BASE_PATH", IT_BASE_PATH);
        String username = DotEnvTestSupport.resolve("mcd.it.webdav.username", "MCD_IT_WEBDAV_USERNAME", null);
        String password = DotEnvTestSupport.resolve("mcd.it.webdav.password", "MCD_IT_WEBDAV_PASSWORD", null);

        Assumptions.assumeTrue(
            username != null && password != null,
            "跳过 OpenList WebDAV 联调：请先在 OpenList 挂载可写目录并配置 mcd.it.webdav.username / password"
        );

        StorageConfig config = StorageConfig.builder()
            .sourceId(IT_SOURCE_ID)
            .sourceType(StorageType.WEBDAV)
            .basePath(basePath)
            .endpoint(endpoint)
            .username(username)
            .password(password)
            .build();

        WebDavStorageAdapter adapter = new WebDavStorageAdapter(new StorageProperties());
        String key = "smoke/" + UUID.randomUUID() + ".txt";
        byte[] content = "hello-multiclouddrive-webdav-integration".getBytes(StandardCharsets.UTF_8);

        try {
            StorageProbeResult probe = adapter.probe(config);
            assertThat(probe.reachable()).isTrue();

            adapter.upload(config, key, new ByteArrayInputStream(content), content.length);

            try (InputStream full = adapter.openStream(config, key)) {
                assertThat(full.readAllBytes()).isEqualTo(content);
            }
            try (InputStream slice = adapter.openRangeStream(config, key, RANGE_START, RANGE_END)) {
                assertThat(new String(slice.readAllBytes(), StandardCharsets.UTF_8)).isEqualTo("multi");
            }

            List<RemoteEntry> entries = adapter.listObjects(config, "smoke");
            assertThat(entries).extracting(RemoteEntry::objectKey).contains(key);
        } finally {
            try {
                adapter.delete(config, key);
            } catch (RuntimeException ex) {
                log.warn("清理 WebDAV 联调测试对象失败: {}", ex.getMessage());
            }
        }
    }

    /**
     * 解析WebDAV端点地址：优先返回显式配置的端点，否则基于端口配置拼接默认端点
     *
     * @return WebDAV端点地址
     */
    private String resolveEndpoint() {
        String explicit = DotEnvTestSupport.resolve("mcd.it.webdav.endpoint", "MCD_IT_WEBDAV_ENDPOINT", null);
        if (explicit != null) {
            return explicit;
        }
        String port = DotEnvTestSupport.resolve(null, "MCD_OPENLIST_PORT", DEFAULT_OPENLIST_PORT);
        return DEFAULT_ENDPOINT_PREFIX + port + DEFAULT_DAV_PATH;
    }
}
