package com.multiclouddrive.storage.adapter;

import com.multiclouddrive.config.StorageProperties;
import com.multiclouddrive.storage.StorageAdapter;
import com.multiclouddrive.storage.exception.StorageException;
import com.multiclouddrive.storage.model.RemoteEntry;
import com.multiclouddrive.storage.model.StorageConfig;
import com.multiclouddrive.storage.model.StorageProbeResult;
import com.multiclouddrive.storage.model.StorageType;
import com.multiclouddrive.storage.support.BoundedInputStream;
import com.multiclouddrive.storage.support.StoragePathUtils;
import io.minio.BucketExistsArgs;
import io.minio.GetObjectArgs;
import io.minio.GetObjectResponse;
import io.minio.ListObjectsArgs;
import io.minio.MinioClient;
import io.minio.PutObjectArgs;
import io.minio.RemoveObjectArgs;
import io.minio.Result;
import io.minio.errors.ErrorResponseException;
import io.minio.errors.MinioException;
import io.minio.messages.ErrorResponse;
import io.minio.messages.Item;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import okhttp3.Headers;
import okhttp3.OkHttpClient;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 基于 MinIO Java SDK 的 S3 兼容对象存储适配器实现
 * <br>
 * 共享单个带超时配置的 {@link OkHttpClient}，并按 {@code sourceId} 与配置指纹缓存客户端实例；
 * 配置变更时自动重建，避免复用过期凭据
 */
@Slf4j
@Component
public class S3StorageAdapter implements StorageAdapter {

    /**
     * 未知大小流式上传默认分片大小（10 MB）
     */
    private static final long UNKNOWN_SIZE_PART_BYTES = 10L * 1024L * 1024L;

    /**
     * 已知大小流式上传由 SDK 自动计算分片大小
     */
    private static final long AUTO_PART_SIZE = -1L;

    /**
     * 未知对象大小标识
     */
    private static final long UNKNOWN_SIZE = -1L;

    /**
     * 默认内容类型
     */
    private static final String DEFAULT_CONTENT_TYPE = "application/octet-stream";

    /**
     * 标准正斜杠分隔符
     */
    private static final String SLASH = "/";

    /**
     * HTTP 协议头标识
     */
    private static final String HTTP_SCHEME = "http";

    /**
     * HTTPS 协议头标识
     */
    private static final String HTTPS_SCHEME = "https";

    /**
     * S3 对象不存在错误码
     */
    private static final String ERROR_CODE_NO_SUCH_KEY = "NoSuchKey";

    /**
     * S3 对象不存在兼容错误码
     */
    private static final String ERROR_CODE_NO_SUCH_OBJECT = "NoSuchObject";

    /**
     * S3 范围请求非法错误码
     */
    private static final String ERROR_CODE_INVALID_RANGE = "InvalidRange";

    /**
     * 未知上游错误码兜底值
     */
    private static final String ERROR_CODE_UNKNOWN = "UNKNOWN";

    /**
     * 无法获取响应对象时的默认 HTTP 状态码
     */
    private static final int HTTP_STATUS_UNKNOWN = 0;

    /**
     * HTTP 404 状态码
     */
    private static final int HTTP_NOT_FOUND = 404;

    /**
     * HTTP 416 状态码
     */
    private static final int HTTP_RANGE_NOT_SATISFIABLE = 416;

    /**
     * 配置指纹摘要算法名称
     */
    private static final String FINGERPRINT_HASH_ALGORITHM = "SHA-256";

    /**
     * 配置指纹字段分隔符
     */
    private static final String FINGERPRINT_DELIMITER = "|";

    /**
     * 配置指纹字段长度前缀分隔符
     */
    private static final String FINGERPRINT_LENGTH_SEPARATOR = ":";

    /**
     * 纳秒转毫秒换算因子
     */
    private static final long NANOS_PER_MILLISECOND = 1_000_000L;

    /**
     * 客户端缓存初始容量
     */
    private static final int INITIAL_CACHE_CAPACITY = 16;

    /**
     * ETag 首尾双引号字符
     */
    private static final char QUOTE_CHAR = '"';

    /**
     * 带双引号包裹的 ETag 最小长度
     */
    private static final int MIN_QUOTED_ETAG_LENGTH = 2;

    /**
     * HTTP Content-Range 响应头名称
     */
    private static final String HEADER_CONTENT_RANGE = "Content-Range";

    /**
     * Content-Range 总长度未知通配符
     */
    private static final String CONTENT_RANGE_WILDCARD = "*";

    /**
     * Content-Range 正则起始偏移捕获组下标
     */
    private static final int CONTENT_RANGE_GROUP_START = 1;

    /**
     * Content-Range 正则结束偏移捕获组下标
     */
    private static final int CONTENT_RANGE_GROUP_END = 2;

    /**
     * Content-Range 正则总长度捕获组下标
     */
    private static final int CONTENT_RANGE_GROUP_TOTAL = 3;

    /**
     * 标准 HTTP 字节范围响应头格式（如 {@code bytes 0-99/500} 或 {@code bytes 0-99/*}）
     */
    private static final Pattern CONTENT_RANGE_PATTERN =
        Pattern.compile("^bytes\\s+(\\d+)-(\\d+)/(\\d+|\\*)$", Pattern.CASE_INSENSITIVE);

    /**
     * 存储适配层基础配置属性
     */
    private final StorageProperties storageProperties;

    /**
     * 共享的 OkHttp 客户端，测试构造器中可为 {@code null}
     */
    private final OkHttpClient sharedHttpClient;

    /**
     * MinIO 客户端创建工厂（测试用）
     */
    private final MinioClientFactory clientFactory;

    /**
     * 按存储源 ID 缓存的客户端实例及对应配置指纹
     */
    private final ConcurrentMap<Long, CachedMinioClient> clientCache =
        new ConcurrentHashMap<>(INITIAL_CACHE_CAPACITY);

    /**
     * 构造默认 S3 对象存储适配器并初始化共享 HTTP 客户端
     *
     * @param storageProperties 存储适配层基础配置属性
     */
    @Autowired
    public S3StorageAdapter(StorageProperties storageProperties) {
        this.storageProperties = storageProperties;
        this.sharedHttpClient = new OkHttpClient.Builder()
            .connectTimeout(Duration.ofMillis(storageProperties.getConnectTimeoutMs()))
            .readTimeout(Duration.ofMillis(storageProperties.getReadTimeoutMs()))
            .writeTimeout(Duration.ofMillis(storageProperties.getWriteTimeoutMs()))
            .build();
        this.clientFactory = this::buildDefaultMinioClient;
    }

    /**
     * 使用自定义客户端工厂构造适配器（测试用）
     *
     * @param storageProperties 存储适配层基础配置属性
     * @param clientFactory     客户端创建工厂
     */
    S3StorageAdapter(StorageProperties storageProperties, MinioClientFactory clientFactory) {
        this.storageProperties = storageProperties;
        this.sharedHttpClient = null;
        this.clientFactory = clientFactory;
    }

    @Override
    public boolean supports(String sourceType) {
        return sourceType != null && StorageType.S3.name().equalsIgnoreCase(sourceType.trim());
    }

    @Override
    public StorageProbeResult probe(StorageConfig config) {
        long startNanos = System.nanoTime();
        try {
            validateConfig(config);
            MinioClient client = getClient(config);
            boolean exists = client.bucketExists(
                BucketExistsArgs.builder()
                    .bucket(config.getBucket().trim())
                    .build()
            );
            long latencyMs = elapsedMillis(startNanos);
            if (!exists) {
                return StorageProbeResult.offline(latencyMs, "目标存储桶不存在");
            }
            Long totalBytes = config.getQuotaBytes();
            return StorageProbeResult.reachable(
                latencyMs,
                storageProperties.getDegradedLatencyThresholdMs(),
                totalBytes,
                null,
                "S3 存储桶可达"
            );
        } catch (StorageException ex) {
            return StorageProbeResult.offline(elapsedMillis(startNanos), ex.getMessage());
        } catch (ErrorResponseException ex) {
            log.warn("探测 S3 存储桶失败，错误码: {}", extractErrorCode(ex));
            return StorageProbeResult.offline(elapsedMillis(startNanos), "S3 存储桶探测失败，请检查权限与端点配置");
        } catch (MinioException | IOException | GeneralSecurityException | IllegalArgumentException ex) {
            log.warn("探测 S3 存储桶异常: {}", ex.getClass().getSimpleName());
            return StorageProbeResult.offline(elapsedMillis(startNanos), "S3 存储源连接失败");
        }
    }

    @Override
    public void upload(StorageConfig config, String key, InputStream in, long size) {
        if (in == null) {
            throw StorageException.badRequest("上传输入流不能为空");
        }
        validateConfig(config);
        String fullObjectKey = StoragePathUtils.joinObjectKey(config.getBasePath(), key);
        boolean knownSize = size >= 0L;
        long objectSize = knownSize ? size : UNKNOWN_SIZE;
        long partSize = knownSize ? AUTO_PART_SIZE : UNKNOWN_SIZE_PART_BYTES;

        try {
            MinioClient client = getClient(config);
            client.putObject(
                PutObjectArgs.builder()
                    .bucket(config.getBucket().trim())
                    .object(fullObjectKey)
                    .stream(in, objectSize, partSize)
                    .contentType(DEFAULT_CONTENT_TYPE)
                    .build()
            );
        } catch (StorageException ex) {
            throw ex;
        } catch (Exception ex) {
            throw translateException("上传 S3 对象失败", ex);
        }
    }

    @Override
    public InputStream openStream(StorageConfig config, String key) {
        validateConfig(config);
        String fullObjectKey = StoragePathUtils.joinObjectKey(config.getBasePath(), key);
        try {
            MinioClient client = getClient(config);
            return client.getObject(
                GetObjectArgs.builder()
                    .bucket(config.getBucket().trim())
                    .object(fullObjectKey)
                    .build()
            );
        } catch (StorageException ex) {
            throw ex;
        } catch (Exception ex) {
            throw translateException("读取 S3 对象流失败", ex);
        }
    }

    @Override
    public InputStream openRangeStream(StorageConfig config, String key, long start, long end) {
        long maxBytes = StoragePathUtils.computeMaxRangeBytes(start, end);
        validateConfig(config);
        String fullObjectKey = StoragePathUtils.joinObjectKey(config.getBasePath(), key);
        Long length = (end - start == Long.MAX_VALUE) ? null : maxBytes;

        GetObjectResponse response = null;
        boolean handoff = false;
        try {
            MinioClient client = getClient(config);
            GetObjectArgs.Builder builder = GetObjectArgs.builder()
                .bucket(config.getBucket().trim())
                .object(fullObjectKey)
                .offset(start);
            if (length != null) {
                builder.length(length);
            }
            response = client.getObject(builder.build());
            validateContentRangeHeader(response.headers(), start);
            InputStream bounded = new BoundedInputStream(response, maxBytes);
            handoff = true;
            return bounded;
        } catch (StorageException ex) {
            throw ex;
        } catch (Exception ex) {
            throw translateException("分片读取 S3 对象流失败", ex);
        } finally {
            if (!handoff) {
                closeQuietly(response);
            }
        }
    }

    @Override
    public void delete(StorageConfig config, String key) {
        validateConfig(config);
        String fullObjectKey = StoragePathUtils.joinObjectKey(config.getBasePath(), key);
        try {
            MinioClient client = getClient(config);
            client.removeObject(
                RemoveObjectArgs.builder()
                    .bucket(config.getBucket().trim())
                    .object(fullObjectKey)
                    .build()
            );
        } catch (ErrorResponseException ex) {
            if (isNotFoundError(ex)) {
                return;
            }
            throw translateException("删除 S3 对象失败", ex);
        } catch (StorageException ex) {
            throw ex;
        } catch (Exception ex) {
            throw translateException("删除 S3 对象失败", ex);
        }
    }

    @Override
    public List<RemoteEntry> listObjects(StorageConfig config, String prefix) {
        validateConfig(config);
        String basePrefix = StoragePathUtils.normalizePrefix(config.getBasePath());
        String subPrefix = StoragePathUtils.normalizePrefix(prefix);
        String queryPrefix = buildQueryPrefix(basePrefix, subPrefix);

        List<RemoteEntry> entries = new ArrayList<>();
        try {
            MinioClient client = getClient(config);
            Iterable<Result<Item>> results = client.listObjects(
                ListObjectsArgs.builder()
                    .bucket(config.getBucket().trim())
                    .prefix(queryPrefix)
                    .recursive(true)
                    .build()
            );
            for (Result<Item> result : results) {
                Item item = result.get();
                if (item == null || item.isDir()) {
                    continue;
                }
                String objectName = item.objectName();
                if (objectName == null || objectName.isBlank() || objectName.endsWith(SLASH)) {
                    continue;
                }
                String relativeKey = StoragePathUtils.stripBasePrefix(basePrefix, objectName);
                Instant lastModified = item.lastModified() != null ? item.lastModified().toInstant() : null;
                entries.add(new RemoteEntry(
                    relativeKey,
                    Math.max(0L, item.size()),
                    lastModified,
                    DEFAULT_CONTENT_TYPE,
                    stripQuotes(item.etag())
                ));
            }
        } catch (StorageException ex) {
            throw ex;
        } catch (Exception ex) {
            throw translateException("列举 S3 对象失败", ex);
        }
        entries.sort(Comparator.comparing(RemoteEntry::objectKey));
        return entries;
    }

    /**
     * 从缓存中移除指定存储源对应的 MinIO 客户端实例
     *
     * @param sourceId 存储源 ID
     */
    public void evictClient(Long sourceId) {
        if (sourceId != null) {
            clientCache.remove(sourceId);
        }
    }

    /**
     * 容器销毁时清理客户端缓存并释放共享 HTTP 连接池与调度线程池
     */
    @PreDestroy
    public void shutdown() {
        clientCache.clear();
        if (sharedHttpClient != null) {
            sharedHttpClient.dispatcher().executorService().shutdown();
            sharedHttpClient.connectionPool().evictAll();
        }
    }

    private MinioClient getClient(StorageConfig config) {
        Long sourceId = config.getSourceId();
        if (sourceId == null) {
            return clientFactory.create(config);
        }
        String fingerprint = buildConfigFingerprint(config);
        CachedMinioClient cached = clientCache.compute(sourceId, (id, existing) -> {
            if (existing != null && existing.fingerprint().equals(fingerprint)) {
                return existing;
            }
            return new CachedMinioClient(fingerprint, clientFactory.create(config));
        });
        return cached.client();
    }

    private MinioClient buildDefaultMinioClient(StorageConfig config) {
        MinioClient.Builder builder = MinioClient.builder()
            .endpoint(config.getEndpoint().trim())
            .credentials(config.getAccessKey(), config.getSecretKey())
            .httpClient(sharedHttpClient);
        if (config.getRegion() != null && !config.getRegion().isBlank()) {
            builder.region(config.getRegion().trim());
        }
        MinioClient client = builder.build();
        if (Boolean.FALSE.equals(config.getPathStyleAccess())) {
            client.enableVirtualStyleEndpoint();
        }
        return client;
    }

    private void validateConfig(StorageConfig config) {
        if (config == null) {
            throw StorageException.badRequest("S3 存储源配置不能为空");
        }
        validateEndpoint(config.getEndpoint());
        if (config.getBucket() == null || config.getBucket().isBlank()) {
            throw StorageException.badRequest("S3 存储桶名称不能为空");
        }
        if (config.getAccessKey() == null || config.getAccessKey().isBlank()) {
            throw StorageException.badRequest("S3 AccessKey 不能为空");
        }
        if (config.getSecretKey() == null || config.getSecretKey().isBlank()) {
            throw StorageException.badRequest("S3 SecretKey 不能为空");
        }
        StoragePathUtils.normalizePrefix(config.getBasePath());
    }

    private void validateEndpoint(String rawEndpoint) {
        if (rawEndpoint == null || rawEndpoint.isBlank()) {
            throw StorageException.badRequest("S3 端点地址不能为空");
        }
        URI uri;
        try {
            uri = URI.create(rawEndpoint.trim());
        } catch (IllegalArgumentException ex) {
            throw StorageException.badRequest("S3 端点地址格式非法");
        }
        String scheme = uri.getScheme() != null ? uri.getScheme().toLowerCase(Locale.ROOT) : "";
        boolean validScheme = HTTP_SCHEME.equals(scheme) || HTTPS_SCHEME.equals(scheme);
        if (!validScheme || uri.getHost() == null || uri.getHost().isBlank()) {
            throw StorageException.badRequest("S3 端点地址必须为合法的 HTTP 或 HTTPS URL");
        }
        if (uri.getRawUserInfo() != null) {
            throw StorageException.badRequest("S3 端点地址不允许内嵌认证信息，请通过专用凭据字段配置");
        }
    }

    /**
     * 校验 S3 分片读取响应的 {@code Content-Range} 头，防止不兼容服务端忽略 Range 返回全量对象
     *
     * @param headers       上游响应头
     * @param expectedStart 请求的起始字节偏移（含）
     */
    private void validateContentRangeHeader(Headers headers, long expectedStart) {
        String contentRange = headers != null ? headers.get(HEADER_CONTENT_RANGE) : null;
        if (contentRange == null || contentRange.isBlank()) {
            throw StorageException.unavailable("S3 服务端不支持 Range 分片读取");
        }
        Matcher matcher = CONTENT_RANGE_PATTERN.matcher(contentRange.trim());
        if (!matcher.matches()) {
            throw StorageException.unavailable("S3 服务端返回的 Content-Range 格式非法");
        }
        try {
            long respStart = Long.parseLong(matcher.group(CONTENT_RANGE_GROUP_START));
            long respEnd = Long.parseLong(matcher.group(CONTENT_RANGE_GROUP_END));
            if (respStart != expectedStart || respEnd < respStart) {
                throw StorageException.unavailable("S3 服务端返回的 Range 区间与请求不匹配");
            }
            String totalToken = matcher.group(CONTENT_RANGE_GROUP_TOTAL);
            if (!CONTENT_RANGE_WILDCARD.equals(totalToken)) {
                long total = Long.parseLong(totalToken);
                if (respEnd >= total) {
                    throw StorageException.unavailable("S3 服务端返回的 Range 区间超出对象总长度");
                }
            }
        } catch (NumberFormatException ex) {
            throw StorageException.unavailable("S3 服务端返回的 Content-Range 数值非法", ex);
        }
    }

    /**
     * 静默关闭未移交调用方的响应输入流
     *
     * @param stream 待关闭输入流，为空时忽略
     */
    private void closeQuietly(InputStream stream) {
        if (stream == null) {
            return;
        }
        try {
            stream.close();
        } catch (IOException ex) {
            log.debug("关闭未移交的 S3 响应流失败: {}", ex.getClass().getSimpleName());
        }
    }

    private String buildQueryPrefix(String basePrefix, String subPrefix) {
        if (basePrefix.isEmpty()) {
            return subPrefix;
        }
        if (subPrefix.isEmpty()) {
            return basePrefix + SLASH;
        }
        return basePrefix + SLASH + subPrefix;
    }

    private StorageException translateException(String actionMessage, Exception ex) {
        if (ex instanceof ErrorResponseException errorEx) {
            String code = extractErrorCode(errorEx);
            int status = errorEx.response() != null ? errorEx.response().code() : HTTP_STATUS_UNKNOWN;
            if (isNotFoundError(code, status)) {
                return StorageException.notFound("目标 S3 对象不存在");
            }
            if (ERROR_CODE_INVALID_RANGE.equals(code) || status == HTTP_RANGE_NOT_SATISFIABLE) {
                return StorageException.badRequest("Range 字节区间超出 S3 对象长度");
            }
            log.warn("{}，S3 错误码: {}, HTTP 状态: {}", actionMessage, code, status);
            return StorageException.unavailable(actionMessage + "（上游错误码: " + code + "）", errorEx);
        }
        log.warn("{}，异常类型: {}", actionMessage, ex.getClass().getSimpleName());
        return StorageException.unavailable(actionMessage, ex);
    }

    private boolean isNotFoundError(ErrorResponseException ex) {
        int status = ex.response() != null ? ex.response().code() : HTTP_STATUS_UNKNOWN;
        return isNotFoundError(extractErrorCode(ex), status);
    }

    private boolean isNotFoundError(String code, int status) {
        return ERROR_CODE_NO_SUCH_KEY.equals(code)
            || ERROR_CODE_NO_SUCH_OBJECT.equals(code)
            || status == HTTP_NOT_FOUND;
    }

    private String extractErrorCode(ErrorResponseException ex) {
        ErrorResponse response = ex.errorResponse();
        return response != null && response.code() != null ? response.code() : ERROR_CODE_UNKNOWN;
    }

    private String stripQuotes(String etag) {
        if (etag == null || etag.length() < MIN_QUOTED_ETAG_LENGTH) {
            return etag;
        }
        if (etag.charAt(0) == QUOTE_CHAR && etag.charAt(etag.length() - 1) == QUOTE_CHAR) {
            return etag.substring(1, etag.length() - 1);
        }
        return etag;
    }

    private String buildConfigFingerprint(StorageConfig config) {
        String raw = String.join(
            FINGERPRINT_DELIMITER,
            lengthPrefixed(safeString(config.getEndpoint())),
            lengthPrefixed(safeString(config.getRegion())),
            lengthPrefixed(safeString(config.getBucket())),
            lengthPrefixed(rawString(config.getAccessKey())),
            lengthPrefixed(rawString(config.getSecretKey())),
            String.valueOf(config.getPathStyleAccess())
        );
        try {
            MessageDigest digest = MessageDigest.getInstance(FINGERPRINT_HASH_ALGORITHM);
            byte[] hashed = digest.digest(raw.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hashed);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("JVM 不支持 SHA-256 摘要算法", ex);
        }
    }

    /**
     * 对可空字符串执行去空白兜底，用于建连时已执行 trim 的配置项
     *
     * @param value 原始字符串
     * @return 去首尾空白后的字符串；为空时返回空串
     */
    private String safeString(String value) {
        return value == null ? "" : value.trim();
    }

    /**
     * 对可空凭证字符串保留原始空白字符，避免与建连传参不一致
     *
     * @param value 原始凭证字符串
     * @return 原样字符串；为空时返回空串
     */
    private String rawString(String value) {
        return value == null ? "" : value;
    }

    /**
     * 为指纹字段添加长度前缀，避免字段值包含分隔符时产生拼接歧义
     *
     * @param value 已规范化或原始字段值
     * @return 形如 {@code <长度>:<内容>} 的无歧义编码
     */
    private String lengthPrefixed(String value) {
        return value.length() + FINGERPRINT_LENGTH_SEPARATOR + value;
    }

    private long elapsedMillis(long startNanos) {
        return Math.max(0L, (System.nanoTime() - startNanos) / NANOS_PER_MILLISECOND);
    }

    /**
     * MinIO 客户端创建工厂接口（测试用）
     */
    @FunctionalInterface
    interface MinioClientFactory {

        /**
         * 根据运行时存储配置创建 MinIO 客户端
         *
         * @param config 运行时 S3 配置
         * @return MinIO 客户端实例
         */
        MinioClient create(StorageConfig config);
    }

    /**
     * 缓存的 MinIO 客户端及对应配置指纹
     *
     * @param fingerprint 连接参数与凭据 SHA-256 指纹
     * @param client      客户端实例
     */
    private record CachedMinioClient(String fingerprint, MinioClient client) {
    }
}
