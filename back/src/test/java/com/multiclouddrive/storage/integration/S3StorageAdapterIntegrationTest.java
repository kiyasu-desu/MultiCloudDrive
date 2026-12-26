package com.multiclouddrive.storage.integration;

import com.multiclouddrive.config.StorageProperties;
import com.multiclouddrive.storage.adapter.S3StorageAdapter;
import com.multiclouddrive.storage.model.RemoteEntry;
import com.multiclouddrive.storage.model.StorageConfig;
import com.multiclouddrive.storage.model.StorageProbeResult;
import com.multiclouddrive.storage.model.StorageType;
import io.minio.BucketExistsArgs;
import io.minio.MakeBucketArgs;
import io.minio.MinioClient;
import lombok.extern.slf4j.Slf4j;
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
 * {@link S3StorageAdapter} 可选真实 MinIO 容器联调测试
 * <br>
 * 默认离线测试不会执行；启动 {@code docker compose --profile test-storage up -d} 后，
 * 可通过 {@code -Dmcd.integration.storage=true} 开启验证
 */
@Slf4j
@Tag("integration")
@EnabledIfSystemProperty(named = "mcd.integration.storage", matches = "true")
class S3StorageAdapterIntegrationTest {

    /**
     * 默认测试 MinIO 端点前缀
     */
    private static final String DEFAULT_ENDPOINT_PREFIX = "http://localhost:";

    /**
     * 默认测试 MinIO 端口
     */
    private static final String DEFAULT_MINIO_PORT = "9000";

    /**
     * 默认测试 MinIO 用户名
     */
    private static final String DEFAULT_ACCESS_KEY = "minioadmin";

    /**
     * 默认测试 MinIO 口令占位值
     */
    private static final String DEFAULT_SECRET_KEY = "minioadmin_change_me";

    /**
     * 默认测试存储桶名称
     */
    private static final String DEFAULT_BUCKET = "mcd-it-test";

    /**
     * 联调测试基准对象前缀
     */
    private static final String IT_BASE_PREFIX = "it-suite";

    /**
     * 联调测试使用的虚拟存储源 ID
     */
    private static final long IT_SOURCE_ID = 999L;

    /**
     * Range 分片验证起始字节偏移
     */
    private static final long RANGE_START = 6L;

    /**
     * Range 分片验证结束字节偏移
     */
    private static final long RANGE_END = 10L;

    /**
     * 验证真实 MinIO 容器的探活、上传、整读、分片读、列举与删除闭环
     *
     * @throws Exception 远端操作失败时抛出
     */
    @Test
    void shouldCompleteFullLifecycleAgainstMinioContainer() throws Exception {
        String endpoint = resolveEndpoint();
        String accessKey = DotEnvTestSupport.resolve("mcd.it.s3.accessKey", "MINIO_ROOT_USER", DEFAULT_ACCESS_KEY);
        String secretKey = DotEnvTestSupport.resolve("mcd.it.s3.secretKey", "MINIO_ROOT_PASSWORD", DEFAULT_SECRET_KEY);
        String bucket = DotEnvTestSupport.resolve("mcd.it.s3.bucket", null, DEFAULT_BUCKET);

        ensureBucketExists(endpoint, accessKey, secretKey, bucket);

        StorageConfig config = StorageConfig.builder()
            .sourceId(IT_SOURCE_ID)
            .sourceType(StorageType.S3)
            .basePath(IT_BASE_PREFIX)
            .endpoint(endpoint)
            .bucket(bucket)
            .accessKey(accessKey)
            .secretKey(secretKey)
            .pathStyleAccess(Boolean.TRUE)
            .build();

        S3StorageAdapter adapter = new S3StorageAdapter(new StorageProperties());
        String key = "smoke/" + UUID.randomUUID() + ".txt";
        byte[] content = "hello-multiclouddrive-s3-integration".getBytes(StandardCharsets.UTF_8);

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
                log.warn("清理 S3 联调测试对象失败: {}", ex.getMessage());
            } finally {
                adapter.shutdown();
            }
        }
    }

    private String resolveEndpoint() {
        String explicit = DotEnvTestSupport.resolve("mcd.it.s3.endpoint", null, null);
        if (explicit != null) {
            return explicit;
        }
        String port = DotEnvTestSupport.resolve(null, "MCD_MINIO_API_PORT", DEFAULT_MINIO_PORT);
        return DEFAULT_ENDPOINT_PREFIX + port;
    }

    private void ensureBucketExists(String endpoint, String accessKey, String secretKey, String bucket)
        throws Exception {
        MinioClient admin = MinioClient.builder()
            .endpoint(endpoint)
            .credentials(accessKey, secretKey)
            .build();
        if (!admin.bucketExists(BucketExistsArgs.builder().bucket(bucket).build())) {
            admin.makeBucket(MakeBucketArgs.builder().bucket(bucket).build());
        }
    }
}
