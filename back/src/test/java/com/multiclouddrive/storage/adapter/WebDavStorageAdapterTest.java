package com.multiclouddrive.storage.adapter;

import com.github.sardine.Sardine;
import com.multiclouddrive.common.api.ErrorCode;
import com.multiclouddrive.config.StorageProperties;
import com.multiclouddrive.storage.exception.StorageException;
import com.multiclouddrive.storage.model.HealthStatus;
import com.multiclouddrive.storage.model.RemoteEntry;
import com.multiclouddrive.storage.model.StorageConfig;
import com.multiclouddrive.storage.model.StorageProbeResult;
import com.multiclouddrive.storage.model.StorageType;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.util.UriUtils;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link WebDavStorageAdapter} 单元测试，基于 JDK 内置 {@link HttpServer} 验证真实 RFC 4918 协议交互
 */
class WebDavStorageAdapterTest {

    /**
     * 测试用认证用户名
     */
    private static final String TEST_USERNAME = "dav-user";

    /**
     * 测试用认证密码（仅单元测试使用）
     */
    private static final String TEST_PASSWORD = "dav-secret-password-never-leak";

    /**
     * 预期 Basic 认证请求头值
     */
    private static final String EXPECTED_AUTH_HEADER = "Basic " + Base64.getEncoder()
        .encodeToString((TEST_USERNAME + ":" + TEST_PASSWORD).getBytes(StandardCharsets.UTF_8));

    /**
     * WebDAV 根挂载前缀
     */
    private static final String DAV_ROOT = "/dav";

    /**
     * HTTP 200 状态码
     */
    private static final int HTTP_OK = 200;

    /**
     * HTTP 201 状态码
     */
    private static final int HTTP_CREATED = 201;

    /**
     * HTTP 204 状态码
     */
    private static final int HTTP_NO_CONTENT = 204;

    /**
     * HTTP 206 状态码
     */
    private static final int HTTP_PARTIAL_CONTENT = 206;

    /**
     * HTTP 207 Multi-Status 状态码
     */
    private static final int HTTP_MULTI_STATUS = 207;

    /**
     * HTTP 401 状态码
     */
    private static final int HTTP_UNAUTHORIZED = 401;

    /**
     * HTTP 404 状态码
     */
    private static final int HTTP_NOT_FOUND = 404;

    /**
     * HTTP 405 状态码
     */
    private static final int HTTP_METHOD_NOT_ALLOWED = 405;

    /**
     * HTTP 409 状态码
     */
    private static final int HTTP_CONFLICT = 409;

    /**
     * HTTP 416 状态码
     */
    private static final int HTTP_RANGE_NOT_SATISFIABLE = 416;

    /**
     * HTTP 500 状态码
     */
    private static final int HTTP_INTERNAL_SERVER_ERROR = 500;

    /**
     * 模拟服务器已用配额字节数
     */
    private static final long TEST_QUOTA_USED = 1_024L;

    /**
     * 模拟服务器可用配额字节数
     */
    private static final long TEST_QUOTA_AVAILABLE = 4_096L;

    /**
     * 配置兜底逻辑配额字节数
     */
    private static final long TEST_CONFIG_QUOTA = 8_192L;

    /**
     * Range 测试起始偏移
     */
    private static final long RANGE_START = 6L;

    /**
     * Range 测试结束偏移
     */
    private static final long RANGE_END = 15L;

    /**
     * 未知大小标识
     */
    private static final long UNKNOWN_SIZE = -1L;

    /**
     * 测试用连接超时时间（毫秒）
     */
    private static final int TEST_CONNECT_TIMEOUT_MS = 1_000;

    /**
     * 测试用短读写超时时间（毫秒）
     */
    private static final int SHORT_TIMEOUT_MS = 150;

    /**
     * 测试用长读写超时时间（毫秒）
     */
    private static final int LONG_TIMEOUT_MS = 2_000;

    /**
     * 模拟慢速上传响应延迟（毫秒），介于短超时与长超时之间
     */
    private static final long SLOW_PUT_DELAY_MS = 400L;

    /**
     * 工厂超时断言用读取超时时间（毫秒）
     */
    private static final int RECORDED_READ_TIMEOUT_MS = 1_200;

    /**
     * 工厂超时断言用写入超时时间（毫秒）
     */
    private static final int RECORDED_WRITE_TIMEOUT_MS = 3_400;

    /**
     * 探活降级阈值测试配置（毫秒）
     */
    private static final int PROBE_DEGRADED_THRESHOLD_MS = 150;

    /**
     * 模拟配额 PROPFIND 延迟（毫秒）
     */
    private static final long QUOTA_PROPFIND_DELAY_MS = 300L;

    /**
     * 配额延迟计入探活耗时后的最小预期值（毫秒）
     */
    private static final long MIN_EXPECTED_QUOTA_LATENCY_MS = 250L;

    /**
     * 识别配额 PROPFIND 请求体的关键字
     */
    private static final String QUOTA_REQUEST_MARKER = "quota-available-bytes";

    /**
     * 本地嵌入式 WebDAV 测试服务端
     */
    private HttpServer server;

    /**
     * 内存中的集合路径集合（规范解码后且无尾斜杠，根为 {@code /dav}）
     */
    private Set<String> collections;

    /**
     * 内存中的文件对象映射（键为规范解码后完整路径）
     */
    private Map<String, FakeDavFile> files;

    /**
     * 记录全部 PROPFIND 请求的 Depth 头
     */
    private List<String> recordedPropfindDepths;

    /**
     * 记录全部 GET 请求的 Range 头
     */
    private List<String> recordedRangeHeaders;

    /**
     * 记录首次 PUT 请求是否携带认证头
     */
    private List<String> recordedPutAuthHeaders;

    /**
     * 控制 PROPFIND 是否返回配额属性
     */
    private AtomicBoolean includeQuotaProps;

    /**
     * 控制 GET 是否强制返回 500
     */
    private AtomicBoolean forceServerErrorOnGet;

    /**
     * 控制 GET 是否忽略 Range 头直接返回 200 全量内容
     */
    private AtomicBoolean ignoreRangeAndReturnFullBody;

    /**
     * 控制 GET 是否返回超出请求区间长度的 206 响应体
     */
    private AtomicBoolean returnOversizedPartialBody;

    /**
     * 控制 GET 在 206 响应中是否返回起始偏移不匹配的 Content-Range 头
     */
    private AtomicBoolean returnMismatchedContentRange;

    /**
     * 控制 PUT 响应前模拟延迟（毫秒）
     */
    private AtomicLong putDelayMs;

    /**
     * 控制配额 PROPFIND 响应前模拟延迟（毫秒）
     */
    private AtomicLong quotaPropfindDelayMs;

    /**
     * 默认 WebDAV 存储源配置
     */
    private StorageConfig baseConfig;

    /**
     * 被测 WebDAV 存储适配器
     */
    private WebDavStorageAdapter adapter;

    /**
     * 启动本地嵌入式 WebDAV 测试服务端并初始化被测适配器
     *
     * @throws IOException 启动 HTTP 服务失败时抛出
     */
    @BeforeEach
    void setUp() throws IOException {
        collections = ConcurrentHashMap.newKeySet();
        collections.add(DAV_ROOT);
        files = new ConcurrentHashMap<>();
        recordedPropfindDepths = new CopyOnWriteArrayList<>();
        recordedRangeHeaders = new CopyOnWriteArrayList<>();
        recordedPutAuthHeaders = new CopyOnWriteArrayList<>();
        includeQuotaProps = new AtomicBoolean(true);
        forceServerErrorOnGet = new AtomicBoolean(false);
        ignoreRangeAndReturnFullBody = new AtomicBoolean(false);
        returnOversizedPartialBody = new AtomicBoolean(false);
        returnMismatchedContentRange = new AtomicBoolean(false);
        putDelayMs = new AtomicLong(0L);
        quotaPropfindDelayMs = new AtomicLong(0L);

        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(DAV_ROOT, this::handleDavRequest);
        server.start();

        int port = server.getAddress().getPort();

        String baseEndpoint = "http://127.0.0.1:" + port + DAV_ROOT;
        baseConfig = StorageConfig.builder()
            .sourceId(30L)
            .sourceType(StorageType.WEBDAV)
            .basePath("/")
            .quotaBytes(TEST_CONFIG_QUOTA)
            .endpoint(baseEndpoint)
            .username(TEST_USERNAME)
            .password(TEST_PASSWORD)
            .build();
        adapter = new WebDavStorageAdapter(new StorageProperties());
    }

    /**
     * 关闭本地嵌入式 WebDAV 测试服务端
     */
    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
        }
    }

    /**
     * 验证适配器仅支持 WEBDAV 类型
     */
    @Test
    void shouldSupportOnlyWebDavType() {
        assertThat(adapter.supports("WEBDAV")).isTrue();
        assertThat(adapter.supports("webdav")).isTrue();
        assertThat(adapter.supports(StorageType.WEBDAV)).isTrue();
        assertThat(adapter.supports("LOCAL")).isFalse();
        assertThat(adapter.supports("S3")).isFalse();
        assertThat(adapter.supports((String) null)).isFalse();
        assertThat(adapter.supports((StorageType) null)).isFalse();
    }

    /**
     * 验证探活可解析配额、无配额时回退逻辑配额并正确处理认证失败与非法协议
     */
    @Test
    void shouldProbeOnlineWithQuotaAndHandleOfflineErrors() {
        StorageProbeResult onlineWithQuota = adapter.probe(baseConfig);
        assertThat(onlineWithQuota.reachable()).isTrue();
        assertThat(onlineWithQuota.status()).isEqualTo(HealthStatus.ONLINE);
        assertThat(onlineWithQuota.totalBytes()).isEqualTo(TEST_QUOTA_USED + TEST_QUOTA_AVAILABLE);
        assertThat(onlineWithQuota.usedBytes()).isEqualTo(TEST_QUOTA_USED);

        includeQuotaProps.set(false);
        StorageProbeResult onlineFallbackQuota = adapter.probe(baseConfig);
        assertThat(onlineFallbackQuota.reachable()).isTrue();
        assertThat(onlineFallbackQuota.totalBytes()).isEqualTo(TEST_CONFIG_QUOTA);
        assertThat(onlineFallbackQuota.usedBytes()).isNull();

        StorageConfig wrongPassword = baseConfig.toBuilder().password("wrong-" + TEST_PASSWORD).build();
        StorageProbeResult unauthorized = adapter.probe(wrongPassword);
        assertThat(unauthorized.reachable()).isFalse();
        assertThat(unauthorized.status()).isEqualTo(HealthStatus.OFFLINE);
        assertThat(unauthorized.message()).doesNotContain(TEST_PASSWORD);

        StorageConfig missingBase = baseConfig.toBuilder().basePath("/not-exist-root").build();
        assertThat(adapter.probe(missingBase).status()).isEqualTo(HealthStatus.OFFLINE);

        StorageConfig invalidScheme = baseConfig.toBuilder().endpoint("ftp://127.0.0.1:21/dav").build();
        assertThat(adapter.probe(invalidScheme).status()).isEqualTo(HealthStatus.OFFLINE);
    }

    /**
     * 验证深层中文/特殊字符路径上传自动执行 MKCOL 且首次 PUT 即携带抢占式 Basic Auth
     *
     * @throws IOException 读取流失败时抛出
     */
    @Test
    void shouldUploadNestedUnicodePathWithAutoMkcolAndPreemptiveAuth() throws IOException {
        String key = "课程资料/2026 论文#1 50%.txt";
        byte[] knownContent = "已知长度中文内容-v1".getBytes(StandardCharsets.UTF_8);
        byte[] unknownContent = "未知长度流内容-v2".getBytes(StandardCharsets.UTF_8);

        adapter.upload(baseConfig, key, new ByteArrayInputStream(knownContent), knownContent.length);
        assertThat(recordedPutAuthHeaders).isNotEmpty();
        assertThat(recordedPutAuthHeaders.getFirst()).isEqualTo(EXPECTED_AUTH_HEADER);

        try (InputStream in = adapter.openStream(baseConfig, key)) {
            assertThat(in.readAllBytes()).isEqualTo(knownContent);
        }

        String unknownKey = "课程资料/stream-unknown.txt";
        adapter.upload(baseConfig, unknownKey, new ByteArrayInputStream(unknownContent), UNKNOWN_SIZE);
        try (InputStream in = adapter.openStream(baseConfig, unknownKey)) {
            assertThat(in.readAllBytes()).isEqualTo(unknownContent);
        }
    }

    /**
     * 验证 Range 请求头精确透传、流关闭时幂等释放底层 Sardine 客户端以及异常资源释放
     *
     * @throws IOException 流读取或关闭失败时抛出
     */
    @Test
    void shouldReadExactRangeAndCloseUnderlyingSardineOnStreamClose() throws IOException {
        String key = "range/demo.txt";
        byte[] data = "0123456789abcdefghijklmnopqrstuvwxyz".getBytes(StandardCharsets.UTF_8);
        adapter.upload(baseConfig, key, new ByteArrayInputStream(data), data.length);

        try (InputStream slice = adapter.openRangeStream(baseConfig, key, RANGE_START, RANGE_END)) {
            assertThat(slice.readAllBytes())
                .isEqualTo(Arrays.copyOfRange(data, (int) RANGE_START, (int) RANGE_END + 1));
        }
        assertThat(recordedRangeHeaders).containsExactly("bytes=6-15");

        assertThatThrownBy(() -> adapter.openRangeStream(baseConfig, key, -1L, 5L))
            .isInstanceOf(StorageException.class)
            .extracting(ex -> ((StorageException) ex).getErrorCode())
            .isEqualTo(ErrorCode.BAD_REQUEST);
        assertThatThrownBy(() -> adapter.openRangeStream(baseConfig, key, 10L, 5L))
            .isInstanceOf(StorageException.class)
            .extracting(ex -> ((StorageException) ex).getErrorCode())
            .isEqualTo(ErrorCode.BAD_REQUEST);
        assertThatThrownBy(() -> adapter.openRangeStream(baseConfig, key, 999L, 1050L))
            .isInstanceOf(StorageException.class)
            .extracting(ex -> ((StorageException) ex).getErrorCode())
            .isEqualTo(ErrorCode.BAD_REQUEST);
        assertThatThrownBy(() -> adapter.openStream(baseConfig, "range/missing.txt"))
            .isInstanceOf(StorageException.class)
            .extracting(ex -> ((StorageException) ex).getErrorCode())
            .isEqualTo(ErrorCode.NOT_FOUND);

        Sardine observableOk = mock(Sardine.class);
        when(observableOk.get(anyString(), anyMap()))
            .thenReturn(new ByteArrayInputStream("ok".getBytes(StandardCharsets.UTF_8)));
        AtomicInteger createdCount = new AtomicInteger();
        WebDavStorageAdapter observableAdapter = new WebDavStorageAdapter(
            new StorageProperties(),
            (cfg, uri, socketTimeoutMs) -> {
                createdCount.incrementAndGet();
                return observableOk;
            }
        );

        InputStream wrapped = observableAdapter.openRangeStream(baseConfig, key, 0L, 1L);
        assertThat(new String(wrapped.readAllBytes(), StandardCharsets.UTF_8)).isEqualTo("ok");
        wrapped.close();
        wrapped.close();
        verify(observableOk, times(1)).shutdown();
        assertThat(createdCount.get()).isEqualTo(1);

        Sardine observableFail = mock(Sardine.class);
        when(observableFail.get(anyString(), anyMap())).thenThrow(new IOException("boom"));
        WebDavStorageAdapter failingAdapter = new WebDavStorageAdapter(
            new StorageProperties(),
            (cfg, uri, socketTimeoutMs) -> observableFail
        );
        assertThatThrownBy(() -> failingAdapter.openRangeStream(baseConfig, key, 0L, 1L))
            .isInstanceOf(StorageException.class)
            .extracting(ex -> ((StorageException) ex).getErrorCode())
            .isEqualTo(ErrorCode.STORAGE_UNAVAILABLE);
        verify(observableFail, times(1)).shutdown();
    }

    /**
     * 验证删除文件具备幂等性（重复删除返回 404 时不抛异常）
     */
    @Test
    void shouldDeleteFileIdempotently() {
        String key = "cleanup/to-remove.txt";
        byte[] content = "bye".getBytes(StandardCharsets.UTF_8);
        adapter.upload(baseConfig, key, new ByteArrayInputStream(content), content.length);
        assertThat(files).containsKey(DAV_ROOT + "/" + key);

        adapter.delete(baseConfig, key);
        assertThat(files).doesNotContainKey(DAV_ROOT + "/" + key);

        adapter.delete(baseConfig, key);
    }

    /**
     * 验证使用 Depth: 1 迭代 BFS 递归遍历多级中文目录并跳过自身条目
     */
    @Test
    void shouldListObjectsViaDepthOneBfsWithUnicodeAndSkipSelfAndCycles() {
        byte[] a = "alpha".getBytes(StandardCharsets.UTF_8);
        byte[] b = "beta-content".getBytes(StandardCharsets.UTF_8);
        byte[] c = "gamma".getBytes(StandardCharsets.UTF_8);

        adapter.upload(baseConfig, "root.txt", new ByteArrayInputStream(a), a.length);
        adapter.upload(baseConfig, "课程资料/设计 报告.txt", new ByteArrayInputStream(b), b.length);
        adapter.upload(baseConfig, "课程资料/子目录/readme.md", new ByteArrayInputStream(c), c.length);

        List<RemoteEntry> allEntries = adapter.listObjects(baseConfig, "");
        assertThat(allEntries)
            .extracting(RemoteEntry::objectKey)
            .containsExactly("root.txt", "课程资料/子目录/readme.md", "课程资料/设计 报告.txt");
        assertThat(recordedPropfindDepths).isNotEmpty().allMatch("1"::equals);

        RemoteEntry designEntry = allEntries.get(2);
        assertThat(designEntry.fileSize()).isEqualTo(b.length);
        assertThat(designEntry.lastModified()).isNotNull();
        assertThat(designEntry.mimeType()).isNotBlank();
        assertThat(designEntry.etag()).isEqualTo("etag-b");

        recordedPropfindDepths.clear();
        List<RemoteEntry> subEntries = adapter.listObjects(baseConfig, "课程资料");
        assertThat(subEntries)
            .extracting(RemoteEntry::objectKey)
            .containsExactly("课程资料/子目录/readme.md", "课程资料/设计 报告.txt");
        assertThat(recordedPropfindDepths).isNotEmpty().allMatch("1"::equals);
    }

    /**
     * 验证 401 认证失败与 500 服务端异常统一映射为 STORAGE_UNAVAILABLE 且不泄露密码
     */
    @Test
    void shouldTranslateAuthAndServerErrorsWithoutLeakingPassword() {
        StorageConfig wrongAuth = baseConfig.toBuilder().password("bad-" + TEST_PASSWORD).build();
        assertThatThrownBy(() -> adapter.openStream(wrongAuth, "any.txt"))
            .isInstanceOf(StorageException.class)
            .satisfies(ex -> {
                assertThat(((StorageException) ex).getErrorCode()).isEqualTo(ErrorCode.STORAGE_UNAVAILABLE);
                assertThat(ex.getMessage()).doesNotContain(TEST_PASSWORD);
            });

        String key = "err/server.txt";
        byte[] content = "data".getBytes(StandardCharsets.UTF_8);
        adapter.upload(baseConfig, key, new ByteArrayInputStream(content), content.length);

        forceServerErrorOnGet.set(true);
        assertThatThrownBy(() -> adapter.openStream(baseConfig, key))
            .isInstanceOf(StorageException.class)
            .satisfies(ex -> {
                assertThat(((StorageException) ex).getErrorCode()).isEqualTo(ErrorCode.STORAGE_UNAVAILABLE);
                assertThat(ex.getMessage()).doesNotContain(TEST_PASSWORD);
            });
    }

    /**
     * 验证拒绝非法端点与路径穿越键
     */
    @Test
    void shouldRejectInvalidEndpointOrTraversalKey() {
        assertThatThrownBy(() -> adapter.openStream(baseConfig, "../secret.txt"))
            .isInstanceOf(StorageException.class)
            .extracting(ex -> ((StorageException) ex).getErrorCode())
            .isEqualTo(ErrorCode.BAD_REQUEST);

        StorageConfig blankEndpoint = baseConfig.toBuilder().endpoint("   ").build();
        assertThatThrownBy(() -> adapter.openStream(blankEndpoint, "file.txt"))
            .isInstanceOf(StorageException.class)
            .extracting(ex -> ((StorageException) ex).getErrorCode())
            .isEqualTo(ErrorCode.BAD_REQUEST);

        StorageConfig ftpEndpoint = baseConfig.toBuilder().endpoint("ftp://127.0.0.1/dav").build();
        assertThatThrownBy(() -> adapter.openStream(ftpEndpoint, "file.txt"))
            .isInstanceOf(StorageException.class)
            .extracting(ex -> ((StorageException) ex).getErrorCode())
            .isEqualTo(ErrorCode.BAD_REQUEST);
    }

    /**
     * 验证 WebDAV 端点包含内嵌认证信息时被拒绝且错误消息不泄露密码
     */
    @Test
    void shouldRejectEndpointWithEmbeddedCredentials() {
        StorageConfig embeddedConfig = baseConfig.toBuilder()
            .endpoint("http://user:embed-dav-pass@127.0.0.1/dav")
            .build();

        StorageProbeResult probeResult = adapter.probe(embeddedConfig);
        assertThat(probeResult.reachable()).isFalse();
        assertThat(probeResult.status()).isEqualTo(HealthStatus.OFFLINE);
        assertThat(probeResult.message()).doesNotContain("embed-dav-pass");

        assertThatThrownBy(() -> adapter.openStream(embeddedConfig, "file.txt"))
            .isInstanceOf(StorageException.class)
            .satisfies(ex -> {
                assertThat(((StorageException) ex).getErrorCode()).isEqualTo(ErrorCode.BAD_REQUEST);
                assertThat(ex.getMessage()).doesNotContain("embed-dav-pass");
            });
    }

    /**
     * 验证 WebDAV 探活延迟包含配额查询耗时，超阈值时判定为 DEGRADED
     */
    @Test
    void shouldIncludeQuotaLookupDurationInProbeLatency() {
        StorageProperties properties = new StorageProperties();
        properties.setDegradedLatencyThresholdMs(PROBE_DEGRADED_THRESHOLD_MS);
        properties.setReadTimeoutMs(LONG_TIMEOUT_MS);
        WebDavStorageAdapter slowQuotaAdapter = new WebDavStorageAdapter(properties);

        // 预热 JAXB 与 HTTP 客户端初始化，避免冷启动耗时干扰延迟采样断言
        assertThat(slowQuotaAdapter.probe(baseConfig).reachable()).isTrue();

        quotaPropfindDelayMs.set(QUOTA_PROPFIND_DELAY_MS);
        StorageProbeResult result = slowQuotaAdapter.probe(baseConfig);
        assertThat(result.reachable()).isTrue();
        assertThat(result.latencyMs()).isGreaterThanOrEqualTo(MIN_EXPECTED_QUOTA_LATENCY_MS);
        assertThat(result.status()).isEqualTo(HealthStatus.DEGRADED);
    }

    /**
     * 验证服务端忽略 Range 并返回 200 OK 时拒绝返回全量流
     */
    @Test
    void shouldRejectRangeStreamWhenServerIgnoresRangeWithHttp200() {
        String key = "range/ignored-200.txt";
        byte[] data = "0123456789abcdefghijklmnopqrstuvwxyz".getBytes(StandardCharsets.UTF_8);
        adapter.upload(baseConfig, key, new ByteArrayInputStream(data), data.length);

        ignoreRangeAndReturnFullBody.set(true);
        assertThatThrownBy(() -> adapter.openRangeStream(baseConfig, key, RANGE_START, RANGE_END))
            .isInstanceOf(StorageException.class)
            .satisfies(ex -> {
                assertThat(((StorageException) ex).getErrorCode()).isEqualTo(ErrorCode.STORAGE_UNAVAILABLE);
                assertThat(ex.getMessage()).contains("Range");
            });
    }

    /**
     * 验证服务端返回 206 但响应体超出请求区间时安全截断至精确字节长度
     *
     * @throws IOException 读取流失败时抛出
     */
    @Test
    void shouldTruncateRangeStreamToRequestedLengthWhenServerOvershoots206() throws IOException {
        String key = "range/overshoot-206.txt";
        byte[] data = "0123456789abcdefghijklmnopqrstuvwxyz".getBytes(StandardCharsets.UTF_8);
        adapter.upload(baseConfig, key, new ByteArrayInputStream(data), data.length);

        returnOversizedPartialBody.set(true);
        try (InputStream slice = adapter.openRangeStream(baseConfig, key, RANGE_START, RANGE_END)) {
            byte[] actual = slice.readAllBytes();
            byte[] expected = Arrays.copyOfRange(data, (int) RANGE_START, (int) RANGE_END + 1);
            assertThat(actual).hasSize(expected.length).isEqualTo(expected);
        }
    }

    /**
     * 验证服务端返回 206 但 Content-Range 起始偏移与请求不匹配时拒绝移交流
     */
    @Test
    void shouldRejectWebDav206WithMismatchedContentRangeOffset() {
        String key = "range/mismatched-206.txt";
        byte[] data = "0123456789abcdefghijklmnopqrstuvwxyz".getBytes(StandardCharsets.UTF_8);
        adapter.upload(baseConfig, key, new ByteArrayInputStream(data), data.length);

        returnMismatchedContentRange.set(true);
        assertThatThrownBy(() -> adapter.openRangeStream(baseConfig, key, RANGE_START, RANGE_END))
            .isInstanceOf(StorageException.class)
            .extracting(ex -> ((StorageException) ex).getErrorCode())
            .isEqualTo(ErrorCode.STORAGE_UNAVAILABLE);
    }

    /**
     * 验证上传请求使用 writeTimeoutMs 作为底层 Socket 超时而非 readTimeoutMs
     *
     * @throws IOException 读取上传内容失败时抛出
     */
    @Test
    void shouldApplyWriteTimeoutToUploadRequests() throws IOException {
        byte[] payload = "slow-upload-payload".getBytes(StandardCharsets.UTF_8);

        StorageProperties longWriteProps = new StorageProperties();
        longWriteProps.setConnectTimeoutMs(TEST_CONNECT_TIMEOUT_MS);
        longWriteProps.setReadTimeoutMs(SHORT_TIMEOUT_MS);
        longWriteProps.setWriteTimeoutMs(LONG_TIMEOUT_MS);
        WebDavStorageAdapter longWriteAdapter = new WebDavStorageAdapter(longWriteProps);

        putDelayMs.set(SLOW_PUT_DELAY_MS);
        String slowKey = "slow-upload.txt";
        longWriteAdapter.upload(baseConfig, slowKey, new ByteArrayInputStream(payload), payload.length);
        try (InputStream in = adapter.openStream(baseConfig, slowKey)) {
            assertThat(in.readAllBytes()).isEqualTo(payload);
        }

        StorageProperties shortWriteProps = new StorageProperties();
        shortWriteProps.setConnectTimeoutMs(TEST_CONNECT_TIMEOUT_MS);
        shortWriteProps.setReadTimeoutMs(LONG_TIMEOUT_MS);
        shortWriteProps.setWriteTimeoutMs(SHORT_TIMEOUT_MS);
        WebDavStorageAdapter shortWriteAdapter = new WebDavStorageAdapter(shortWriteProps);

        assertThatThrownBy(() ->
            shortWriteAdapter.upload(baseConfig, "timeout-upload.txt", new ByteArrayInputStream(payload), payload.length)
        )
            .isInstanceOf(StorageException.class)
            .extracting(ex -> ((StorageException) ex).getErrorCode())
            .isEqualTo(ErrorCode.STORAGE_UNAVAILABLE);

        StorageProperties recordedProps = new StorageProperties();
        recordedProps.setReadTimeoutMs(RECORDED_READ_TIMEOUT_MS);
        recordedProps.setWriteTimeoutMs(RECORDED_WRITE_TIMEOUT_MS);
        List<Integer> recordedTimeouts = new CopyOnWriteArrayList<>();
        Sardine stubClient = mock(Sardine.class);
        when(stubClient.get(anyString())).thenReturn(new ByteArrayInputStream(payload));
        when(stubClient.get(anyString(), anyMap())).thenReturn(new ByteArrayInputStream(payload));
        when(stubClient.list(anyString(), org.mockito.ArgumentMatchers.anyInt())).thenReturn(List.of());
        WebDavStorageAdapter recordingAdapter = new WebDavStorageAdapter(
            recordedProps,
            (cfg, uri, socketTimeoutMs) -> {
                recordedTimeouts.add(socketTimeoutMs);
                return stubClient;
            }
        );

        recordingAdapter.upload(baseConfig, "recorded.txt", new ByteArrayInputStream(payload), payload.length);
        recordingAdapter.probe(baseConfig);
        try (InputStream full = recordingAdapter.openStream(baseConfig, "recorded.txt")) {
            assertThat(full.readAllBytes()).isEqualTo(payload);
        }
        try (InputStream range = recordingAdapter.openRangeStream(baseConfig, "recorded.txt", 0L, 3L)) {
            assertThat(range.readAllBytes()).hasSize(4);
        }
        recordingAdapter.delete(baseConfig, "recorded.txt");
        recordingAdapter.listObjects(baseConfig, "");

        assertThat(recordedTimeouts).containsExactly(
            RECORDED_WRITE_TIMEOUT_MS,
            RECORDED_READ_TIMEOUT_MS,
            RECORDED_READ_TIMEOUT_MS,
            RECORDED_READ_TIMEOUT_MS,
            RECORDED_READ_TIMEOUT_MS,
            RECORDED_READ_TIMEOUT_MS
        );
    }

    /**
     * 处理DAV请求，进行认证校验并按请求方法分发处理
     *
     * @param exchange HTTP交换对象
     * @throws IOException IO异常时抛出
     */
    private void handleDavRequest(HttpExchange exchange) throws IOException {
        try (exchange) {
            String auth = exchange.getRequestHeaders().getFirst("Authorization");
            if (!EXPECTED_AUTH_HEADER.equals(auth)) {
                exchange.getResponseHeaders().set("WWW-Authenticate", "Basic realm=\"dav-test\"");
                sendEmpty(exchange, HTTP_UNAUTHORIZED);
                return;
            }

            String method = exchange.getRequestMethod();
            String decodedPath = normalizeDecodedPath(exchange.getRequestURI().getRawPath());

            switch (method) {
                case "PROPFIND" -> handlePropfind(exchange, decodedPath);
                case "MKCOL" -> handleMkcol(exchange, decodedPath);
                case "HEAD" -> handleHead(exchange, decodedPath);
                case "PUT" -> handlePut(exchange, decodedPath, auth);
                case "GET" -> handleGet(exchange, decodedPath);
                case "DELETE" -> handleDelete(exchange, decodedPath);
                default -> sendEmpty(exchange, HTTP_METHOD_NOT_ALLOWED);
            }
        }
    }

    /**
     * 处理 WebDAV PROPFIND 请求，根据请求路径返回集合或文件的属性响应
     *
     * @param exchange    HTTP 交换对象，用于读取请求头并发送响应
     * @param decodedPath 解码后的请求路径
     * @throws IOException 发送响应或写入响应体失败时抛出
     */
    private void handlePropfind(HttpExchange exchange, String decodedPath) throws IOException {
        String requestBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        long quotaDelay = quotaPropfindDelayMs.get();
        if (quotaDelay > 0L && requestBody.contains(QUOTA_REQUEST_MARKER)) {
            try {
                Thread.sleep(quotaDelay);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                return;
            }
        }
        String depth = exchange.getRequestHeaders().getFirst("Depth");
        recordedPropfindDepths.add(depth == null ? "" : depth);

        boolean isCollection = collections.contains(decodedPath);
        FakeDavFile singleFile = files.get(decodedPath);
        if (!isCollection && singleFile == null) {
            sendEmpty(exchange, HTTP_NOT_FOUND);
            return;
        }

        StringBuilder xml = new StringBuilder();
        xml.append("<?xml version=\"1.0\" encoding=\"utf-8\"?>");
        xml.append("<D:multistatus xmlns:D=\"DAV:\">");
        if (isCollection) {
            appendCollectionResponse(xml, decodedPath);
            if ("1".equals(depth)) {
                String prefix = decodedPath + "/";
                for (String col : collections) {
                    if (isDirectChild(prefix, col)) {
                        appendCollectionResponse(xml, col);
                    }
                }
                for (Map.Entry<String, FakeDavFile> entry : files.entrySet()) {
                    if (isDirectChild(prefix, entry.getKey())) {
                        appendFileResponse(xml, entry.getKey(), entry.getValue());
                    }
                }
            }
        } else {
            appendFileResponse(xml, decodedPath, singleFile);
        }
        xml.append("</D:multistatus>");

        byte[] body = xml.toString().getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/xml; charset=utf-8");
        exchange.sendResponseHeaders(HTTP_MULTI_STATUS, body.length);
        exchange.getResponseBody().write(body);
    }

    /**
     * 处理MKCOL请求，创建集合
     *
     * @param exchange    HTTP交换对象
     * @param decodedPath 解码后的集合路径
     * @throws IOException IO异常
     */
    private void handleMkcol(HttpExchange exchange, String decodedPath) throws IOException {
        if (collections.contains(decodedPath)) {
            sendEmpty(exchange, HTTP_METHOD_NOT_ALLOWED);
            return;
        }
        String parent = parentPath(decodedPath);
        if (!collections.contains(parent)) {
            sendEmpty(exchange, HTTP_CONFLICT);
            return;
        }
        collections.add(decodedPath);
        sendEmpty(exchange, HTTP_CREATED);
    }

    /**
     * 处理HEAD请求，根据解码后的路径判断资源是否存在并设置响应状态码
     *
     * @param exchange    HTTP交换对象，用于发送响应头
     * @param decodedPath 解码后的请求路径
     * @throws IOException 发送响应头时发生I/O异常
     */
    private void handleHead(HttpExchange exchange, String decodedPath) throws IOException {
        if (collections.contains(decodedPath) || files.containsKey(decodedPath)) {
            exchange.sendResponseHeaders(HTTP_OK, -1);
            return;
        }
        exchange.sendResponseHeaders(HTTP_NOT_FOUND, -1);
    }

    /**
     * 处理 PUT 请求，将请求体内容保存为指定路径的模拟 WebDAV 文件资源
     *
     * @param exchange    HTTP 交换对象
     * @param decodedPath 解码后的目标路径
     * @param auth        认证信息
     * @throws IOException 读取请求体或发送响应时抛出
     */
    private void handlePut(HttpExchange exchange, String decodedPath, String auth) throws IOException {
        recordedPutAuthHeaders.add(auth);
        String parent = parentPath(decodedPath);
        if (!collections.contains(parent)) {
            sendEmpty(exchange, HTTP_CONFLICT);
            return;
        }
        byte[] content = exchange.getRequestBody().readAllBytes();
        long delayMs = putDelayMs.get();
        if (delayMs > 0L) {
            try {
                Thread.sleep(delayMs);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                return;
            }
        }
        String etag = content.length == 12 ? "\"etag-b\"" : "\"etag-" + content.length + "\"";
        files.put(decodedPath, new FakeDavFile(content, "text/plain", etag, Instant.now()));
        sendEmpty(exchange, HTTP_CREATED);
    }

    /**
     * 处理GET请求，按路径返回文件内容，并支持Range范围请求。
     *
     * @param exchange    HTTP交换对象，用于读取请求和写入响应
     * @param decodedPath 解码后的请求路径
     * @throws IOException 发送响应或写入响应体发生I/O异常时抛出
     */
    private void handleGet(HttpExchange exchange, String decodedPath) throws IOException {
        if (forceServerErrorOnGet.get()) {
            sendEmpty(exchange, HTTP_INTERNAL_SERVER_ERROR);
            return;
        }
        FakeDavFile file = files.get(decodedPath);
        if (file == null) {
            sendEmpty(exchange, HTTP_NOT_FOUND);
            return;
        }
        String rangeHeader = exchange.getRequestHeaders().getFirst("Range");
        if (rangeHeader != null) {
            recordedRangeHeaders.add(rangeHeader);
            if (ignoreRangeAndReturnFullBody.get()) {
                exchange.sendResponseHeaders(HTTP_OK, file.content().length);
                exchange.getResponseBody().write(file.content());
                return;
            }
            String spec = rangeHeader.replace("bytes=", "").trim();
            String[] parts = spec.split("-", -1);
            int start = Integer.parseInt(parts[0]);
            int end = parts[1].isEmpty() ? file.content().length - 1 : Math.min(Integer.parseInt(parts[1]), file.content().length - 1);
            if (start < 0 || start >= file.content().length || end < start) {
                sendEmpty(exchange, HTTP_RANGE_NOT_SATISFIABLE);
                return;
            }
            int sliceEndExclusive = returnOversizedPartialBody.get() ? file.content().length : end + 1;
            byte[] slice = Arrays.copyOfRange(file.content(), start, sliceEndExclusive);
            int contentRangeStart = returnMismatchedContentRange.get() ? 0 : start;
            int contentRangeEnd = returnMismatchedContentRange.get() ? (end - start) : (sliceEndExclusive - 1);
            exchange.getResponseHeaders().set("Content-Range",
                "bytes " + contentRangeStart + "-" + contentRangeEnd + "/" + file.content().length);
            exchange.sendResponseHeaders(HTTP_PARTIAL_CONTENT, slice.length);
            exchange.getResponseBody().write(slice);
            return;
        }
        exchange.sendResponseHeaders(HTTP_OK, file.content().length);
        exchange.getResponseBody().write(file.content());
    }

    /**
     * 处理删除请求
     *
     * @param exchange    HTTP交换对象
     * @param decodedPath 解码后的文件路径
     * @throws IOException 发生I/O异常时抛出
     */
    private void handleDelete(HttpExchange exchange, String decodedPath) throws IOException {
        if (files.remove(decodedPath) == null) {
            sendEmpty(exchange, HTTP_NOT_FOUND);
            return;
        }
        sendEmpty(exchange, HTTP_NO_CONTENT);
    }

    /**
     * 向XML中追加集合资源的响应信息
     *
     * @param xml         用于构建响应内容的XML字符串构建器
     * @param decodedPath 解码后的资源路径
     */
    private void appendCollectionResponse(StringBuilder xml, String decodedPath) {
        xml.append("<D:response>");
        xml.append("<D:href>").append(encodeHref(decodedPath, true)).append("</D:href>");
        xml.append("<D:propstat><D:prop>");
        xml.append("<D:resourcetype><D:collection/></D:resourcetype>");
        if (includeQuotaProps.get()) {
            xml.append("<D:quota-used-bytes>").append(TEST_QUOTA_USED).append("</D:quota-used-bytes>");
            xml.append("<D:quota-available-bytes>").append(TEST_QUOTA_AVAILABLE).append("</D:quota-available-bytes>");
        }
        xml.append("</D:prop><D:status>HTTP/1.1 200 OK</D:status></D:propstat>");
        xml.append("</D:response>");
    }

    /**
     * 将文件响应信息追加到 XML 构建器中
     *
     * @param xml         用于追加 XML 内容的 StringBuilder
     * @param decodedPath 解码后的路径
     * @param file        文件信息对象
     */
    private void appendFileResponse(StringBuilder xml, String decodedPath, FakeDavFile file) {
        String httpDate = DateTimeFormatter.RFC_1123_DATE_TIME
            .format(ZonedDateTime.ofInstant(file.lastModified(), ZoneOffset.UTC));
        xml.append("<D:response>");
        xml.append("<D:href>").append(encodeHref(decodedPath, false)).append("</D:href>");
        xml.append("<D:propstat><D:prop>");
        xml.append("<D:resourcetype/>");
        xml.append("<D:getcontentlength>").append(file.content().length).append("</D:getcontentlength>");
        xml.append("<D:getcontenttype>").append(file.contentType()).append("</D:getcontenttype>");
        xml.append("<D:getetag>").append(file.etag()).append("</D:getetag>");
        xml.append("<D:getlastmodified>").append(httpDate).append("</D:getlastmodified>");
        xml.append("</D:prop><D:status>HTTP/1.1 200 OK</D:status></D:propstat>");
        xml.append("</D:response>");
    }

    /**
     * 判断candidate是否为parentPrefix的直接子节点
     *
     * @param parentPrefix 父节点前缀
     * @param candidate    待判断的节点路径
     * @return 若candidate以parentPrefix开头，且剩余部分非空且不包含“/”，返回true；否则返回false
     */
    private boolean isDirectChild(String parentPrefix, String candidate) {
        if (!candidate.startsWith(parentPrefix)) {
            return false;
        }
        String rest = candidate.substring(parentPrefix.length());
        return !rest.isEmpty() && !rest.contains("/");
    }

    /**
     * 获取解码后路径的父路径
     *
     * @param decodedPath 解码后的路径
     * @return 父路径；若路径无有效父级则返回根路径"/"
     */
    private String parentPath(String decodedPath) {
        int lastSlash = decodedPath.lastIndexOf('/');
        return lastSlash <= 0 ? "/" : decodedPath.substring(0, lastSlash);
    }

    /**
     * 规范化并解码路径
     *
     * @param rawPath 原始路径
     * @return 规范化并解码后的路径
     */
    private String normalizeDecodedPath(String rawPath) {
        String[] segments = rawPath.split("/", -1);
        List<String> decodedSegments = new ArrayList<>();
        for (String segment : segments) {
            if (!segment.isEmpty()) {
                decodedSegments.add(UriUtils.decode(segment, StandardCharsets.UTF_8));
            }
        }
        return "/" + String.join("/", decodedSegments);
    }

    /**
     * 对解码后的路径进行编码，并根据是否为目录补充末尾斜杠。
     *
     * @param decodedPath 解码后的路径
     * @param directory   是否为目录，true时保证返回路径以“/”结尾
     * @return 编码后的路径
     */
    private String encodeHref(String decodedPath, boolean directory) {
        String[] segments = decodedPath.split("/", -1);
        List<String> encoded = new ArrayList<>();
        for (String segment : segments) {
            if (!segment.isEmpty()) {
                encoded.add(UriUtils.encodePathSegment(segment, StandardCharsets.UTF_8));
            }
        }
        String path = "/" + String.join("/", encoded);
        return directory && !path.endsWith("/") ? path + "/" : path;
    }

    /**
     * 发送空响应
     *
     * @param exchange HTTP交换对象
     * @param status   响应状态码
     * @throws IOException 发送响应头时发生IO异常
     */
    private void sendEmpty(HttpExchange exchange, int status) throws IOException {
        exchange.sendResponseHeaders(status, -1);
    }

    /**
     * 模拟 WebDAV 内存文件记录
     *
     * @param content      文件字节内容
     * @param contentType  MIME 类型
     * @param etag         ETag 标识
     * @param lastModified 修改时间
     */
    private record FakeDavFile(byte[] content, String contentType, String etag, Instant lastModified) {
    }
}
