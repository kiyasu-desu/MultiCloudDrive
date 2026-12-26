package com.multiclouddrive.storage.adapter;

import com.multiclouddrive.common.api.ErrorCode;
import com.multiclouddrive.config.StorageProperties;
import com.multiclouddrive.storage.exception.StorageException;
import com.multiclouddrive.storage.model.HealthStatus;
import com.multiclouddrive.storage.model.RemoteEntry;
import com.multiclouddrive.storage.model.StorageConfig;
import com.multiclouddrive.storage.model.StorageProbeResult;
import com.multiclouddrive.storage.model.StorageType;
import io.minio.BucketExistsArgs;
import io.minio.GetObjectArgs;
import io.minio.GetObjectResponse;
import io.minio.ListObjectsArgs;
import io.minio.MinioClient;
import io.minio.PutObjectArgs;
import io.minio.RemoveObjectArgs;
import io.minio.Result;
import io.minio.errors.ErrorResponseException;
import io.minio.messages.ErrorResponse;
import io.minio.messages.Item;
import okhttp3.Headers;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.io.ByteArrayInputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link S3StorageAdapter} 单元测试，通过模拟客户端工厂验证离线行为与异常转译
 */
class S3StorageAdapterTest {

    /**
     * 测试用端点地址
     */
    private static final String TEST_ENDPOINT = "http://localhost:9000";

    /**
     * 测试用存储桶名称
     */
    private static final String TEST_BUCKET = "mcd-test-bucket";

    /**
     * 测试用访问键占位符
     */
    private static final String TEST_ACCESS_KEY = "test-access-key";

    /**
     * 测试用密钥占位符
     */
    private static final String TEST_SECRET_KEY = "test-secret-key-never-leak";

    /**
     * 未知大小流上传的分片大小（10 MB）
     */
    private static final long EXPECTED_UNKNOWN_SIZE_PART_BYTES = 10L * 1024L * 1024L;

    /**
     * 未知对象大小标识
     */
    private static final long UNKNOWN_OBJECT_SIZE = -1L;

    /**
     * 测试配额字节数（10 GB）
     */
    private static final long TEST_QUOTA_BYTES = 10_737_418_240L;

    /**
     * Range 测试起始偏移
     */
    private static final long RANGE_START = 100L;

    /**
     * Range 测试结束偏移
     */
    private static final long RANGE_END = 199L;

    /**
     * Range 测试预期长度
     */
    private static final long EXPECTED_RANGE_LENGTH = 100L;

    /**
     * HTTP Content-Range 响应头名称
     */
    private static final String HEADER_CONTENT_RANGE = "Content-Range";

    /**
     * 超发截断测试结束偏移
     */
    private static final long OVERSHOOT_RANGE_END = 109L;

    /**
     * 超发截断测试预期读取长度
     */
    private static final int EXPECTED_OVERSHOOT_TRUNCATED_LENGTH = 10;

    /**
     * HTTP 403 状态码
     */
    private static final int HTTP_FORBIDDEN = 403;

    /**
     * HTTP 404 状态码
     */
    private static final int HTTP_NOT_FOUND = 404;

    /**
     * HTTP 416 状态码
     */
    private static final int HTTP_RANGE_NOT_SATISFIABLE = 416;

    /**
     * 模拟 MinIO 客户端实例
     */
    private MinioClient mockClient;

    /**
     * 记录模拟工厂被调用的次数
     */
    private AtomicInteger factoryCallCount;

    /**
     * 默认 S3 存储源配置
     */
    private StorageConfig baseConfig;

    /**
     * 被测 S3 存储适配器
     */
    private S3StorageAdapter adapter;

    /**
     * 初始化模拟客户端与被测适配器
     */
    @BeforeEach
    void setUp() {
        mockClient = mock(MinioClient.class);
        factoryCallCount = new AtomicInteger(0);
        baseConfig = StorageConfig.builder()
            .sourceId(10L)
            .sourceType(StorageType.S3)
            .basePath("/archive")
            .quotaBytes(TEST_QUOTA_BYTES)
            .endpoint(TEST_ENDPOINT)
            .region("us-east-1")
            .bucket(TEST_BUCKET)
            .accessKey(TEST_ACCESS_KEY)
            .secretKey(TEST_SECRET_KEY)
            .pathStyleAccess(Boolean.TRUE)
            .build();
        adapter = new S3StorageAdapter(new StorageProperties(), config -> {
            factoryCallCount.incrementAndGet();
            return mockClient;
        });
    }

    /**
     * 验证适配器仅支持 S3 类型
     */
    @Test
    void shouldSupportOnlyS3Type() {
        assertThat(adapter.supports("S3")).isTrue();
        assertThat(adapter.supports("s3")).isTrue();
        assertThat(adapter.supports(StorageType.S3)).isTrue();
        assertThat(adapter.supports("LOCAL")).isFalse();
        assertThat(adapter.supports("WEBDAV")).isFalse();
        assertThat(adapter.supports((String) null)).isFalse();
        assertThat(adapter.supports((StorageType) null)).isFalse();
    }

    /**
     * 验证探活可正确处理可达桶、缺失桶、上游异常与非法配置且不泄露密钥
     *
     * @throws Exception 模拟异常抛出时声明
     */
    @Test
    void shouldProbeOnlineOfflineAndMissingBucket() throws Exception {
        when(mockClient.bucketExists(any(BucketExistsArgs.class))).thenReturn(true);
        StorageProbeResult online = adapter.probe(baseConfig);
        assertThat(online.reachable()).isTrue();
        assertThat(online.status()).isEqualTo(HealthStatus.ONLINE);
        assertThat(online.totalBytes()).isEqualTo(TEST_QUOTA_BYTES);
        assertThat(online.usedBytes()).isNull();

        when(mockClient.bucketExists(any(BucketExistsArgs.class))).thenReturn(false);
        StorageProbeResult missingBucket = adapter.probe(baseConfig);
        assertThat(missingBucket.reachable()).isFalse();
        assertThat(missingBucket.status()).isEqualTo(HealthStatus.OFFLINE);

        when(mockClient.bucketExists(any(BucketExistsArgs.class)))
            .thenThrow(errorResponseException("AccessDenied", HTTP_FORBIDDEN, TEST_SECRET_KEY));
        StorageProbeResult denied = adapter.probe(baseConfig);
        assertThat(denied.reachable()).isFalse();
        assertThat(denied.status()).isEqualTo(HealthStatus.OFFLINE);
        assertThat(denied.message()).doesNotContain(TEST_SECRET_KEY);

        when(mockClient.bucketExists(any(BucketExistsArgs.class))).thenThrow(new IOException("timeout"));
        StorageProbeResult ioError = adapter.probe(baseConfig);
        assertThat(ioError.reachable()).isFalse();
        assertThat(ioError.status()).isEqualTo(HealthStatus.OFFLINE);

        StorageConfig invalidEndpoint = baseConfig.toBuilder().endpoint("ftp://invalid").build();
        assertThat(adapter.probe(invalidEndpoint).status()).isEqualTo(HealthStatus.OFFLINE);

        StorageConfig missingBucketConfig = baseConfig.toBuilder().bucket("  ").build();
        assertThat(adapter.probe(missingBucketConfig).status()).isEqualTo(HealthStatus.OFFLINE);
    }

    /**
     * 验证按 sourceId 缓存客户端、配置变更时自动重建以及无 sourceId 预检不写入缓存
     *
     * @throws Exception 模拟客户端调用失败时声明
     */
    @Test
    void shouldCacheClientBySourceIdAndRebuildWhenCredentialsChange() throws Exception {
        when(mockClient.bucketExists(any(BucketExistsArgs.class))).thenReturn(true);

        adapter.probe(baseConfig);
        adapter.probe(baseConfig);
        assertThat(factoryCallCount.get()).isEqualTo(1);

        StorageConfig rotatedSecret = baseConfig.toBuilder().secretKey("rotated-secret-key").build();
        adapter.probe(rotatedSecret);
        assertThat(factoryCallCount.get()).isEqualTo(2);

        StorageConfig changedEndpoint = rotatedSecret.toBuilder().endpoint("http://localhost:9001").build();
        adapter.probe(changedEndpoint);
        assertThat(factoryCallCount.get()).isEqualTo(3);

        adapter.evictClient(baseConfig.getSourceId());
        adapter.probe(changedEndpoint);
        assertThat(factoryCallCount.get()).isEqualTo(4);

        StorageConfig unsavedConfig = baseConfig.toBuilder().sourceId(null).build();
        adapter.probe(unsavedConfig);
        adapter.probe(unsavedConfig);
        assertThat(factoryCallCount.get()).isEqualTo(6);
    }

    /**
     * 验证 pathStyleAccess 在 null、false 与 true 之间切换时均会重建缓存客户端
     *
     * @throws Exception 模拟客户端调用失败时声明
     */
    @Test
    void shouldRebuildCachedClientWhenPathStyleChangesBetweenNullAndFalse() throws Exception {
        when(mockClient.bucketExists(any(BucketExistsArgs.class))).thenReturn(true);

        StorageConfig nullPathStyle = baseConfig.toBuilder().pathStyleAccess(null).build();
        adapter.probe(nullPathStyle);
        adapter.probe(nullPathStyle);
        assertThat(factoryCallCount.get()).isEqualTo(1);

        StorageConfig falsePathStyle = baseConfig.toBuilder().pathStyleAccess(Boolean.FALSE).build();
        adapter.probe(falsePathStyle);
        assertThat(factoryCallCount.get()).isEqualTo(2);

        StorageConfig truePathStyle = baseConfig.toBuilder().pathStyleAccess(Boolean.TRUE).build();
        adapter.probe(truePathStyle);
        assertThat(factoryCallCount.get()).isEqualTo(3);
    }

    /**
     * 验证 accessKey 或 secretKey 首尾空白变更时会重建缓存客户端，防止复用旧凭证客户端
     *
     * @throws Exception 模拟客户端调用失败时声明
     */
    @Test
    void shouldRebuildCachedClientWhenCredentialWhitespaceChanges() throws Exception {
        when(mockClient.bucketExists(any(BucketExistsArgs.class))).thenReturn(true);

        adapter.probe(baseConfig);
        assertThat(factoryCallCount.get()).isEqualTo(1);

        StorageConfig spacedAccessKey = baseConfig.toBuilder().accessKey(" " + TEST_ACCESS_KEY + " ").build();
        adapter.probe(spacedAccessKey);
        assertThat(factoryCallCount.get()).isEqualTo(2);

        StorageConfig spacedSecretKey = spacedAccessKey.toBuilder().secretKey(TEST_SECRET_KEY + " ").build();
        adapter.probe(spacedSecretKey);
        assertThat(factoryCallCount.get()).isEqualTo(3);
    }

    /**
     * 验证已知长度与未知长度流上传均正确拼接基准前缀与分片参数
     *
     * @throws Exception 捕获参数异常时声明
     */
    @Test
    void shouldUploadKnownSizeAndUnknownSizeStreamsWithBasePathPrefix() throws Exception {
        byte[] content = "hello-minio!".getBytes(StandardCharsets.UTF_8);
        adapter.upload(baseConfig, "docs/a.txt", new ByteArrayInputStream(content), content.length);
        adapter.upload(baseConfig, "docs/b.txt", new ByteArrayInputStream(content), UNKNOWN_OBJECT_SIZE);

        ArgumentCaptor<PutObjectArgs> captor = ArgumentCaptor.forClass(PutObjectArgs.class);
        verify(mockClient, org.mockito.Mockito.times(2)).putObject(captor.capture());

        List<PutObjectArgs> captured = captor.getAllValues();
        PutObjectArgs knownArgs = captured.getFirst();
        assertThat(knownArgs.bucket()).isEqualTo(TEST_BUCKET);
        assertThat(knownArgs.object()).isEqualTo("archive/docs/a.txt");
        assertThat(knownArgs.objectSize()).isEqualTo(content.length);
        assertThat(knownArgs.partSize()).isEqualTo(content.length);
        assertThat(knownArgs.partCount()).isEqualTo(1);

        PutObjectArgs unknownArgs = captured.get(1);
        assertThat(unknownArgs.bucket()).isEqualTo(TEST_BUCKET);
        assertThat(unknownArgs.object()).isEqualTo("archive/docs/b.txt");
        assertThat(unknownArgs.objectSize()).isEqualTo(UNKNOWN_OBJECT_SIZE);
        assertThat(unknownArgs.partSize()).isEqualTo(EXPECTED_UNKNOWN_SIZE_PART_BYTES);
    }

    /**
     * 验证整文件读取与 Range 分片读取向 MinIO 传递精确的偏移量与长度
     *
     * @throws Exception 流读取或参数捕获失败时声明
     */
    @Test
    void shouldOpenStreamAndRangeStreamWithExactOffsetAndLength() throws Exception {
        byte[] fullBytes = "full-object-content".getBytes(StandardCharsets.UTF_8);
        byte[] sliceBytes = "slice".getBytes(StandardCharsets.UTF_8);
        when(mockClient.getObject(any(GetObjectArgs.class)))
            .thenReturn(new GetObjectResponse(Headers.of(), TEST_BUCKET, "us-east-1", "archive/docs/a.txt",
                new ByteArrayInputStream(fullBytes)))
            .thenReturn(new GetObjectResponse(
                Headers.of(HEADER_CONTENT_RANGE, "bytes 100-199/500"),
                TEST_BUCKET, "us-east-1", "archive/docs/a.txt",
                new ByteArrayInputStream(sliceBytes)));

        try (InputStream full = adapter.openStream(baseConfig, "docs/a.txt")) {
            assertThat(full.readAllBytes()).isEqualTo(fullBytes);
        }
        try (InputStream range = adapter.openRangeStream(baseConfig, "docs/a.txt", RANGE_START, RANGE_END)) {
            assertThat(range.readAllBytes()).isEqualTo(sliceBytes);
        }

        ArgumentCaptor<GetObjectArgs> captor = ArgumentCaptor.forClass(GetObjectArgs.class);
        verify(mockClient, org.mockito.Mockito.times(2)).getObject(captor.capture());

        GetObjectArgs fullArgs = captor.getAllValues().getFirst();
        assertThat(fullArgs.bucket()).isEqualTo(TEST_BUCKET);
        assertThat(fullArgs.object()).isEqualTo("archive/docs/a.txt");
        assertThat(fullArgs.offset()).isNull();
        assertThat(fullArgs.length()).isNull();

        GetObjectArgs rangeArgs = captor.getAllValues().get(1);
        assertThat(rangeArgs.bucket()).isEqualTo(TEST_BUCKET);
        assertThat(rangeArgs.object()).isEqualTo("archive/docs/a.txt");
        assertThat(rangeArgs.offset()).isEqualTo(RANGE_START);
        assertThat(rangeArgs.length()).isEqualTo(EXPECTED_RANGE_LENGTH);

        assertThatThrownBy(() -> adapter.openRangeStream(baseConfig, "docs/a.txt", -1L, 10L))
            .isInstanceOf(StorageException.class)
            .extracting(ex -> ((StorageException) ex).getErrorCode())
            .isEqualTo(ErrorCode.BAD_REQUEST);
        assertThatThrownBy(() -> adapter.openRangeStream(baseConfig, "docs/a.txt", 20L, 10L))
            .isInstanceOf(StorageException.class)
            .extracting(ex -> ((StorageException) ex).getErrorCode())
            .isEqualTo(ErrorCode.BAD_REQUEST);
    }

    /**
     * 验证 S3 端点包含内嵌认证信息时被拒绝且错误消息不泄露密码
     */
    @Test
    void shouldRejectEndpointWithEmbeddedCredentials() {
        StorageConfig embeddedConfig = baseConfig.toBuilder()
            .endpoint("http://user:embed-s3-pass@localhost:9000")
            .build();

        StorageProbeResult probeResult = adapter.probe(embeddedConfig);
        assertThat(probeResult.reachable()).isFalse();
        assertThat(probeResult.status()).isEqualTo(HealthStatus.OFFLINE);
        assertThat(probeResult.message()).doesNotContain("embed-s3-pass");

        assertThatThrownBy(() -> adapter.openStream(embeddedConfig, "docs/a.txt"))
            .isInstanceOf(StorageException.class)
            .satisfies(ex -> {
                assertThat(((StorageException) ex).getErrorCode()).isEqualTo(ErrorCode.BAD_REQUEST);
                assertThat(ex.getMessage()).doesNotContain("embed-s3-pass");
            });
    }

    /**
     * 验证 S3 分片响应缺少 Content-Range 头时拒绝返回并关闭底层输入流
     *
     * @throws Exception 模拟客户端异常时声明
     */
    @Test
    void shouldRejectRangeResponseMissingContentRangeAndCloseStream() throws Exception {
        AtomicBoolean closed = new AtomicBoolean(false);
        InputStream trackable = new FilterInputStream(
            new ByteArrayInputStream("full-body-ignored-range".getBytes(StandardCharsets.UTF_8))
        ) {
            @Override
            public void close() throws IOException {
                closed.set(true);
                super.close();
            }
        };
        when(mockClient.getObject(any(GetObjectArgs.class)))
            .thenReturn(new GetObjectResponse(Headers.of(), TEST_BUCKET, "us-east-1", "archive/docs/a.txt", trackable));

        assertThatThrownBy(() -> adapter.openRangeStream(baseConfig, "docs/a.txt", RANGE_START, RANGE_END))
            .isInstanceOf(StorageException.class)
            .extracting(ex -> ((StorageException) ex).getErrorCode())
            .isEqualTo(ErrorCode.STORAGE_UNAVAILABLE);
        assertThat(closed.get()).isTrue();
    }

    /**
     * 验证 S3 分片响应 Content-Range 起始偏移与请求不一致时拒绝返回并关闭底层输入流
     *
     * @throws Exception 模拟客户端异常时声明
     */
    @Test
    void shouldRejectRangeResponseWithMismatchedStartOffsetAndCloseStream() throws Exception {
        AtomicBoolean closed = new AtomicBoolean(false);
        InputStream trackable = new FilterInputStream(
            new ByteArrayInputStream("wrong-range-offset".getBytes(StandardCharsets.UTF_8))
        ) {
            @Override
            public void close() throws IOException {
                closed.set(true);
                super.close();
            }
        };
        when(mockClient.getObject(any(GetObjectArgs.class)))
            .thenReturn(new GetObjectResponse(
                Headers.of(HEADER_CONTENT_RANGE, "bytes 0-99/500"),
                TEST_BUCKET, "us-east-1", "archive/docs/a.txt", trackable
            ));

        assertThatThrownBy(() -> adapter.openRangeStream(baseConfig, "docs/a.txt", RANGE_START, RANGE_END))
            .isInstanceOf(StorageException.class)
            .extracting(ex -> ((StorageException) ex).getErrorCode())
            .isEqualTo(ErrorCode.STORAGE_UNAVAILABLE);
        assertThat(closed.get()).isTrue();
    }

    /**
     * 验证 S3 分片响应体超出请求区间长度时安全截断至精确字节数
     *
     * @throws Exception 模拟客户端或读取流异常时声明
     */
    @Test
    void shouldTruncateS3RangeStreamWhenServerOvershootsRequestedLength() throws Exception {
        byte[] oversizedPayload = "012345678901234567890123456789".getBytes(StandardCharsets.UTF_8);
        when(mockClient.getObject(any(GetObjectArgs.class)))
            .thenReturn(new GetObjectResponse(
                Headers.of(HEADER_CONTENT_RANGE, "bytes 100-129/500"),
                TEST_BUCKET, "us-east-1", "archive/docs/a.txt", new ByteArrayInputStream(oversizedPayload)
            ));

        try (InputStream slice = adapter.openRangeStream(baseConfig, "docs/a.txt", RANGE_START, OVERSHOOT_RANGE_END)) {
            byte[] actual = slice.readAllBytes();
            assertThat(actual)
                .hasSize(EXPECTED_OVERSHOOT_TRUNCATED_LENGTH)
                .isEqualTo(Arrays.copyOfRange(oversizedPayload, 0, EXPECTED_OVERSHOOT_TRUNCATED_LENGTH));
        }
    }

    /**
     * 验证删除对象参数正确且遇到 NoSuchKey 时幂等成功
     *
     * @throws Exception 模拟异常抛出时声明
     */
    @Test
    void shouldDeleteObjectIdempotently() throws Exception {
        adapter.delete(baseConfig, "docs/a.txt");

        ArgumentCaptor<RemoveObjectArgs> captor = ArgumentCaptor.forClass(RemoveObjectArgs.class);
        verify(mockClient).removeObject(captor.capture());
        assertThat(captor.getValue().bucket()).isEqualTo(TEST_BUCKET);
        assertThat(captor.getValue().object()).isEqualTo("archive/docs/a.txt");

        doThrow(errorResponseException("NoSuchKey", HTTP_NOT_FOUND, "not found"))
            .when(mockClient).removeObject(any(RemoveObjectArgs.class));
        adapter.delete(baseConfig, "docs/missing.txt");
    }

    /**
     * 验证 NoSuchBucket（HTTP 404）不会被误吞为幂等删除成功或误判为对象不存在
     *
     * @throws Exception 模拟异常抛出时声明
     */
    @Test
    void shouldNotTreatNoSuchBucket404AsObjectNotFound() throws Exception {
        doThrow(errorResponseException("NoSuchBucket", HTTP_NOT_FOUND, "bucket missing"))
            .when(mockClient).removeObject(any(RemoveObjectArgs.class));
        assertThatThrownBy(() -> adapter.delete(baseConfig, "docs/a.txt"))
            .isInstanceOf(StorageException.class)
            .extracting(ex -> ((StorageException) ex).getErrorCode())
            .isEqualTo(ErrorCode.STORAGE_UNAVAILABLE);

        when(mockClient.getObject(any(GetObjectArgs.class)))
            .thenThrow(errorResponseException("NoSuchBucket", HTTP_NOT_FOUND, "bucket missing"));
        assertThatThrownBy(() -> adapter.openStream(baseConfig, "docs/a.txt"))
            .isInstanceOf(StorageException.class)
            .extracting(ex -> ((StorageException) ex).getErrorCode())
            .isEqualTo(ErrorCode.STORAGE_UNAVAILABLE);
    }

    /**
     * 验证递归列举自动携带基准前缀、剥离前缀、过滤目录占位并剥离 ETag 引号
     */
    @Test
    void shouldListObjectsRecursivelyStripBasePrefixAndSkipDirectories() {
        Item dirItem = mock(Item.class);
        when(dirItem.isDir()).thenReturn(true);
        when(dirItem.objectName()).thenReturn("archive/sub/");

        ZonedDateTime modifiedA = ZonedDateTime.of(2026, 12, 20, 8, 30, 0, 0, ZoneOffset.UTC);
        Item fileB = mock(Item.class);
        when(fileB.isDir()).thenReturn(false);
        when(fileB.objectName()).thenReturn("archive/b.txt");
        when(fileB.size()).thenReturn(20L);
        when(fileB.etag()).thenReturn("\"etag-b\"");
        when(fileB.lastModified()).thenReturn(null);

        Item fileA = mock(Item.class);
        when(fileA.isDir()).thenReturn(false);
        when(fileA.objectName()).thenReturn("archive/sub/a.txt");
        when(fileA.size()).thenReturn(15L);
        when(fileA.etag()).thenReturn("etag-a");
        when(fileA.lastModified()).thenReturn(modifiedA);

        when(mockClient.listObjects(any(ListObjectsArgs.class)))
            .thenReturn(List.of(new Result<>(dirItem), new Result<>(fileB), new Result<>(fileA)));

        List<RemoteEntry> entries = adapter.listObjects(baseConfig, "");

        ArgumentCaptor<ListObjectsArgs> captor = ArgumentCaptor.forClass(ListObjectsArgs.class);
        verify(mockClient).listObjects(captor.capture());
        assertThat(captor.getValue().bucket()).isEqualTo(TEST_BUCKET);
        assertThat(captor.getValue().recursive()).isTrue();
        assertThat(captor.getValue().prefix()).isEqualTo("archive/");

        assertThat(entries)
            .extracting(RemoteEntry::objectKey)
            .containsExactly("b.txt", "sub/a.txt");
        assertThat(entries.get(0).etag()).isEqualTo("etag-b");
        assertThat(entries.get(0).fileSize()).isEqualTo(20L);
        assertThat(entries.get(1).lastModified()).isEqualTo(modifiedA.toInstant());
    }

    /**
     * 验证 MinIO 错误码与 IO 异常准确转译为统一 StorageException 且不泄露密钥
     *
     * @throws Exception 模拟客户端调用失败时声明
     */
    @Test
    void shouldTranslateMinioErrorCodesToStorageException() throws Exception {
        when(mockClient.getObject(any(GetObjectArgs.class)))
            .thenThrow(errorResponseException("NoSuchKey", HTTP_NOT_FOUND, "missing"));
        assertThatThrownBy(() -> adapter.openStream(baseConfig, "docs/missing.txt"))
            .isInstanceOf(StorageException.class)
            .extracting(ex -> ((StorageException) ex).getErrorCode())
            .isEqualTo(ErrorCode.NOT_FOUND);

        when(mockClient.getObject(any(GetObjectArgs.class)))
            .thenThrow(errorResponseException("InvalidRange", HTTP_RANGE_NOT_SATISFIABLE, "range error"));
        assertThatThrownBy(() -> adapter.openRangeStream(baseConfig, "docs/a.txt", 10L, 20L))
            .isInstanceOf(StorageException.class)
            .extracting(ex -> ((StorageException) ex).getErrorCode())
            .isEqualTo(ErrorCode.BAD_REQUEST);

        when(mockClient.getObject(any(GetObjectArgs.class)))
            .thenThrow(errorResponseException("AccessDenied", HTTP_FORBIDDEN, TEST_SECRET_KEY));
        assertThatThrownBy(() -> adapter.openStream(baseConfig, "docs/denied.txt"))
            .isInstanceOf(StorageException.class)
            .satisfies(ex -> {
                assertThat(((StorageException) ex).getErrorCode()).isEqualTo(ErrorCode.STORAGE_UNAVAILABLE);
                assertThat(ex.getMessage()).doesNotContain(TEST_SECRET_KEY);
            });

        when(mockClient.getObject(any(GetObjectArgs.class)))
            .thenThrow(new IOException("network reset"));
        assertThatThrownBy(() -> adapter.openStream(baseConfig, "docs/net.txt"))
            .isInstanceOf(StorageException.class)
            .extracting(ex -> ((StorageException) ex).getErrorCode())
            .isEqualTo(ErrorCode.STORAGE_UNAVAILABLE);

        verify(mockClient, never()).removeObject(any(RemoveObjectArgs.class));
    }

    private ErrorResponseException errorResponseException(String code, int httpStatus, String message) {
        ErrorResponse errorResponse = new ErrorResponse(
            code, message, TEST_BUCKET, "archive/test", "/archive/test", "req-1", "host-1"
        );
        Response response = new Response.Builder()
            .request(new Request.Builder().url(TEST_ENDPOINT + "/" + TEST_BUCKET).build())
            .protocol(Protocol.HTTP_1_1)
            .code(httpStatus)
            .message(code)
            .build();
        return new ErrorResponseException(errorResponse, response, "");
    }
}
