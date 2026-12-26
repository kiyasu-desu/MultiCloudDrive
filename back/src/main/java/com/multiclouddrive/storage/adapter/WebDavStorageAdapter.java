package com.multiclouddrive.storage.adapter;

import com.github.sardine.DavQuota;
import com.github.sardine.DavResource;
import com.github.sardine.Sardine;
import com.github.sardine.impl.SardineException;
import com.github.sardine.impl.SardineImpl;
import com.github.sardine.impl.io.ContentLengthInputStream;
import com.github.sardine.impl.io.HttpMethodReleaseInputStream;
import com.multiclouddrive.config.StorageProperties;
import com.multiclouddrive.storage.StorageAdapter;
import com.multiclouddrive.storage.exception.StorageException;
import com.multiclouddrive.storage.model.RemoteEntry;
import com.multiclouddrive.storage.model.StorageConfig;
import com.multiclouddrive.storage.model.StorageProbeResult;
import com.multiclouddrive.storage.model.StorageType;
import com.multiclouddrive.storage.support.StoragePathUtils;
import lombok.extern.slf4j.Slf4j;
import org.apache.http.HttpEntity;
import org.apache.http.HttpResponse;
import org.apache.http.StatusLine;
import org.apache.http.client.config.RequestConfig;
import org.apache.http.client.methods.CloseableHttpResponse;
import org.apache.http.client.methods.HttpGet;
import org.apache.http.impl.client.HttpClientBuilder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.web.util.UriUtils;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 基于 Sardine 的标准 WebDAV（RFC 4918）存储适配器实现
 * <br>
 * 支持超时控制、抢占式 Basic 认证、路径逐段 RFC 3986 编码、上传前逐级 {@code MKCOL}、
 * {@code Depth: 1} 迭代 BFS 列举以及流关闭时自动释放底层 HTTP 客户端连接
 */
@Slf4j
@Component
public class WebDavStorageAdapter implements StorageAdapter {

    /**
     * HTTP 协议头标识
     */
    private static final String HTTP_SCHEME = "http";

    /**
     * HTTPS 协议头标识
     */
    private static final String HTTPS_SCHEME = "https";

    /**
     * 标准正斜杠分隔符
     */
    private static final String SLASH = "/";

    /**
     * URL 协议与主机分隔符
     */
    private static final String SCHEME_AUTHORITY_SEPARATOR = "://";

    /**
     * 默认内容类型
     */
    private static final String DEFAULT_CONTENT_TYPE = "application/octet-stream";

    /**
     * HTTP Range 请求头名称
     */
    private static final String HEADER_RANGE = "Range";

    /**
     * Range 字节单位前缀
     */
    private static final String RANGE_BYTES_PREFIX = "bytes=";

    /**
     * Range 起止偏移分隔符
     */
    private static final String RANGE_SEPARATOR = "-";

    /**
     * WebDAV PROPFIND Depth 0（仅探测当前节点）
     */
    private static final int DEPTH_ZERO = 0;

    /**
     * WebDAV PROPFIND Depth 1（仅列举直接子节点，避免服务器禁用 infinity）
     */
    private static final int DEPTH_ONE = 1;

    /**
     * 无法获取响应状态行时的默认 HTTP 状态码
     */
    private static final int HTTP_STATUS_UNKNOWN = 0;

    /**
     * HTTP 200 状态码
     */
    private static final int HTTP_OK = 200;

    /**
     * HTTP 206 部分内容状态码
     */
    private static final int HTTP_PARTIAL_CONTENT = 206;

    /**
     * HTTP 300 多重选择状态码
     */
    private static final int HTTP_MULTIPLE_CHOICES = 300;

    /**
     * HTTP 404 状态码
     */
    private static final int HTTP_NOT_FOUND = 404;

    /**
     * HTTP 405 状态码（集合已存在时部分服务端返回 405）
     */
    private static final int HTTP_METHOD_NOT_ALLOWED = 405;

    /**
     * HTTP 416 状态码
     */
    private static final int HTTP_RANGE_NOT_SATISFIABLE = 416;

    /**
     * 输入流读取结束标识
     */
    private static final int STREAM_EOF = -1;

    /**
     * ETag 首尾双引号字符
     */
    private static final char QUOTE_CHAR = '"';

    /**
     * 带双引号包裹的 ETag 最小长度
     */
    private static final int MIN_QUOTED_ETAG_LENGTH = 2;

    /**
     * split 保留空字符串的限制参数
     */
    private static final int SPLIT_KEEP_EMPTY_LIMIT = -1;

    /**
     * 纳秒转毫秒换算因子
     */
    private static final long NANOS_PER_MILLISECOND = 1_000_000L;

    /**
     * 存储适配层基础配置属性
     */
    private final StorageProperties storageProperties;

    /**
     * Sardine 客户端创建工厂（测试用）
     */
    private final SardineClientFactory clientFactory;

    /**
     * 构造默认 WebDAV 存储适配器
     *
     * @param storageProperties 存储适配层基础配置属性
     */
    @Autowired
    public WebDavStorageAdapter(StorageProperties storageProperties) {
        this.storageProperties = storageProperties;
        this.clientFactory = this::buildDefaultClient;
    }

    /**
     * 使用自定义客户端工厂构造适配器（测试用）
     *
     * @param storageProperties 存储适配层基础配置属性
     * @param clientFactory     Sardine 客户端工厂
     */
    WebDavStorageAdapter(StorageProperties storageProperties, SardineClientFactory clientFactory) {
        this.storageProperties = storageProperties;
        this.clientFactory = clientFactory;
    }

    @Override
    public boolean supports(String sourceType) {
        return sourceType != null && StorageType.WEBDAV.name().equalsIgnoreCase(sourceType.trim());
    }

    @Override
    public StorageProbeResult probe(StorageConfig config) {
        long startNanos = System.nanoTime();
        Sardine sardine = null;
        try {
            URI endpointUri = validateAndParseEndpoint(config);
            String basePrefix = StoragePathUtils.normalizePrefix(config.getBasePath());
            String baseUrl = buildResourceUrl(endpointUri, basePrefix, "", true);
            sardine = clientFactory.create(config, endpointUri, storageProperties.getReadTimeoutMs());

            sardine.list(baseUrl, DEPTH_ZERO);
            long latencyMs = elapsedMillis(startNanos);
            Long[] quota = fetchQuota(sardine, baseUrl, config.getQuotaBytes());
            return StorageProbeResult.reachable(
                latencyMs,
                storageProperties.getDegradedLatencyThresholdMs(),
                quota[0],
                quota[1],
                "WebDAV 存储源可达"
            );
        } catch (StorageException ex) {
            return StorageProbeResult.offline(elapsedMillis(startNanos), ex.getMessage());
        } catch (SardineException ex) {
            log.warn("探测 WebDAV 存储源失败，HTTP 状态: {}", ex.getStatusCode());
            return StorageProbeResult.offline(elapsedMillis(startNanos), "WebDAV 存储源探测失败（HTTP " + ex.getStatusCode() + "）");
        } catch (IOException | IllegalArgumentException ex) {
            log.warn("探测 WebDAV 存储源异常: {}", ex.getClass().getSimpleName());
            return StorageProbeResult.offline(elapsedMillis(startNanos), "WebDAV 存储源连接失败");
        } finally {
            shutdownQuietly(sardine);
        }
    }

    @Override
    public void upload(StorageConfig config, String key, InputStream in, long size) {
        if (in == null) {
            throw StorageException.badRequest("上传输入流不能为空");
        }
        URI endpointUri = validateAndParseEndpoint(config);
        String basePrefix = StoragePathUtils.normalizePrefix(config.getBasePath());
        String normalizedKey = StoragePathUtils.normalizeRelativeKey(key);
        String fileUrl = buildResourceUrl(endpointUri, basePrefix, normalizedKey, false);

        Sardine sardine = null;
        try {
            sardine = clientFactory.create(config, endpointUri, storageProperties.getWriteTimeoutMs());
            ensureParentCollections(sardine, endpointUri, basePrefix, normalizedKey);
            if (size >= 0L) {
                sardine.put(fileUrl, in, DEFAULT_CONTENT_TYPE, false, size);
            } else {
                sardine.put(fileUrl, in, DEFAULT_CONTENT_TYPE, false);
            }
        } catch (IOException ex) {
            throw translateException("上传 WebDAV 文件失败", ex);
        } finally {
            shutdownQuietly(sardine);
        }
    }

    @Override
    public InputStream openStream(StorageConfig config, String key) {
        URI endpointUri = validateAndParseEndpoint(config);
        String basePrefix = StoragePathUtils.normalizePrefix(config.getBasePath());
        String normalizedKey = StoragePathUtils.normalizeRelativeKey(key);
        String fileUrl = buildResourceUrl(endpointUri, basePrefix, normalizedKey, false);

        Sardine sardine = null;
        try {
            sardine = clientFactory.create(config, endpointUri, storageProperties.getReadTimeoutMs());
            InputStream stream = sardine.get(fileUrl);
            return new ClosingSardineInputStream(stream, sardine);
        } catch (StorageException ex) {
            shutdownQuietly(sardine);
            throw ex;
        } catch (IOException ex) {
            shutdownQuietly(sardine);
            throw translateException("读取 WebDAV 文件流失败", ex);
        }
    }

    @Override
    public InputStream openRangeStream(StorageConfig config, String key, long start, long end) {
        StoragePathUtils.validateRange(start, end);
        URI endpointUri = validateAndParseEndpoint(config);
        String basePrefix = StoragePathUtils.normalizePrefix(config.getBasePath());
        String normalizedKey = StoragePathUtils.normalizeRelativeKey(key);
        String fileUrl = buildResourceUrl(endpointUri, basePrefix, normalizedKey, false);
        String rangeHeader = RANGE_BYTES_PREFIX + start + RANGE_SEPARATOR + end;
        long maxBytes = computeMaxRangeBytes(start, end);

        Sardine sardine = null;
        try {
            sardine = clientFactory.create(config, endpointUri, storageProperties.getReadTimeoutMs());
            InputStream stream = sardine instanceof RangeAwareSardineImpl rangeAware
                ? rangeAware.getRange(fileUrl, rangeHeader)
                : sardine.get(fileUrl, Map.of(HEADER_RANGE, rangeHeader));
            return new ClosingSardineInputStream(new LimitedInputStream(stream, maxBytes), sardine);
        } catch (StorageException ex) {
            shutdownQuietly(sardine);
            throw ex;
        } catch (IOException ex) {
            shutdownQuietly(sardine);
            throw translateException("分片读取 WebDAV 文件流失败", ex);
        }
    }

    @Override
    public void delete(StorageConfig config, String key) {
        URI endpointUri = validateAndParseEndpoint(config);
        String basePrefix = StoragePathUtils.normalizePrefix(config.getBasePath());
        String normalizedKey = StoragePathUtils.normalizeRelativeKey(key);
        String fileUrl = buildResourceUrl(endpointUri, basePrefix, normalizedKey, false);

        Sardine sardine = null;
        try {
            sardine = clientFactory.create(config, endpointUri, storageProperties.getReadTimeoutMs());
            sardine.delete(fileUrl);
        } catch (SardineException ex) {
            if (ex.getStatusCode() == HTTP_NOT_FOUND) {
                return;
            }
            throw translateException("删除 WebDAV 文件失败", ex);
        } catch (IOException ex) {
            throw translateException("删除 WebDAV 文件失败", ex);
        } finally {
            shutdownQuietly(sardine);
        }
    }

    @Override
    public List<RemoteEntry> listObjects(StorageConfig config, String prefix) {
        URI endpointUri = validateAndParseEndpoint(config);
        String basePrefix = StoragePathUtils.normalizePrefix(config.getBasePath());
        String subPrefix = StoragePathUtils.normalizePrefix(prefix);
        String rootDecodedPath = buildDecodedPath(endpointUri, basePrefix, "");

        Sardine sardine = null;
        try {
            sardine = clientFactory.create(config, endpointUri, storageProperties.getReadTimeoutMs());
            List<DavResource> initial = listWithPrefixFallback(sardine, endpointUri, basePrefix, subPrefix);
            if (initial == null) {
                return List.of();
            }

            List<RemoteEntry> entries = new ArrayList<>();
            Deque<String> queue = new ArrayDeque<>();
            Set<String> visitedDirs = new HashSet<>();

            String startDecodedPath = buildDecodedPath(endpointUri, basePrefix, subPrefix);
            visitedDirs.add(startDecodedPath);
            processDirectoryListing(initial, rootDecodedPath, startDecodedPath, subPrefix, visitedDirs, queue, entries);

            while (!queue.isEmpty()) {
                String dirRelative = queue.poll();
                String dirUrl = buildResourceUrl(endpointUri, basePrefix, dirRelative, true);
                String dirDecodedPath = buildDecodedPath(endpointUri, basePrefix, dirRelative);
                List<DavResource> children = sardine.list(dirUrl, DEPTH_ONE);
                processDirectoryListing(children, rootDecodedPath, dirDecodedPath, subPrefix, visitedDirs, queue, entries);
            }

            entries.sort(Comparator.comparing(RemoteEntry::objectKey));
            return entries;
        } catch (IOException ex) {
            throw translateException("遍历 WebDAV 目录失败", ex);
        } finally {
            shutdownQuietly(sardine);
        }
    }

    /**
     * 按指定前缀列出资源，子前缀路径不存在时回退到父路径查询
     *
     * @param sardine     Sardine客户端
     * @param endpointUri 端点URI
     * @param basePrefix  基础前缀
     * @param subPrefix   子前缀
     * @return 资源列表；回退后的父路径也不存在时返回null
     * @throws IOException 请求失败或遇到非404异常时抛出
     */
    private List<DavResource> listWithPrefixFallback(
        Sardine sardine,
        URI endpointUri,
        String basePrefix,
        String subPrefix
    ) throws IOException {
        String startUrl = buildResourceUrl(endpointUri, basePrefix, subPrefix, true);
        try {
            return sardine.list(startUrl, DEPTH_ONE);
        } catch (SardineException ex) {
            if (ex.getStatusCode() != HTTP_NOT_FOUND || subPrefix.isEmpty()) {
                throw ex;
            }
            String parentRelative = parentRelativePath(subPrefix);
            String parentUrl = buildResourceUrl(endpointUri, basePrefix, parentRelative, true);
            try {
                return sardine.list(parentUrl, DEPTH_ONE);
            } catch (SardineException parentEx) {
                if (parentEx.getStatusCode() == HTTP_NOT_FOUND) {
                    return null;
                }
                throw parentEx;
            }
        }
    }

    /**
     * 处理目录列表，将符合条件的子目录加入待遍历队列，并将符合条件的文件加入远程条目列表
     *
     * @param resources             当前目录下的资源列表，为空时直接返回
     * @param rootDecodedPath       根目录解码路径
     * @param currentDirDecodedPath 当前目录解码路径
     * @param filterPrefix          过滤前缀
     * @param visitedDirs           已访问目录集合，用于避免重复遍历
     * @param queue                 待遍历目录队列
     * @param entries               远程条目列表
     */
    private void processDirectoryListing(
        List<DavResource> resources,
        String rootDecodedPath,
        String currentDirDecodedPath,
        String filterPrefix,
        Set<String> visitedDirs,
        Deque<String> queue,
        List<RemoteEntry> entries
    ) {
        if (resources == null) {
            return;
        }
        String rootDirPrefix = rootDecodedPath.equals(SLASH) ? SLASH : rootDecodedPath + SLASH;
        for (DavResource resource : resources) {
            String decodedHrefPath = extractDecodedPath(resource);
            if (decodedHrefPath == null || decodedHrefPath.equals(currentDirDecodedPath)) {
                continue;
            }
            if (!decodedHrefPath.startsWith(rootDirPrefix)) {
                continue;
            }
            String relativeKey = decodedHrefPath.substring(rootDirPrefix.length());
            if (relativeKey.isEmpty()) {
                continue;
            }
            if (resource.isDirectory()) {
                if (matchesDirectoryPrefix(relativeKey, filterPrefix) && visitedDirs.add(decodedHrefPath)) {
                    queue.add(relativeKey);
                }
            } else if (filterPrefix.isEmpty() || relativeKey.startsWith(filterPrefix)) {
                entries.add(toRemoteEntry(relativeKey, resource));
            }
        }
    }

    /**
     * 判断目录相对键是否匹配指定目录前缀
     *
     * @param dirRelativeKey 目录相对键
     * @param filterPrefix   过滤前缀
     * @return 匹配返回 true，否则返回 false
     */
    private boolean matchesDirectoryPrefix(String dirRelativeKey, String filterPrefix) {
        if (filterPrefix.isEmpty()) {
            return true;
        }
        return dirRelativeKey.startsWith(filterPrefix) || filterPrefix.startsWith(dirRelativeKey + SLASH);
    }

    /**
     * 将DavResource转换为RemoteEntry。
     *
     * @param relativeKey 相对路径键
     * @param resource    WebDAV资源
     * @return 转换后的远程条目
     */
    private RemoteEntry toRemoteEntry(String relativeKey, DavResource resource) {
        long fileSize = resource.getContentLength() != null ? Math.max(0L, resource.getContentLength()) : 0L;
        Instant lastModified = resource.getModified() != null ? resource.getModified().toInstant() : null;
        String mimeType = (resource.getContentType() == null || resource.getContentType().isBlank())
            ? DEFAULT_CONTENT_TYPE
            : resource.getContentType();
        return new RemoteEntry(relativeKey, fileSize, lastModified, mimeType, stripQuotes(resource.getEtag()));
    }

    /**
     * 确保指定规范化键的父级目录集合存在，逐级创建缺失的目录
     *
     * @param sardine       Sardine客户端实例
     * @param endpointUri   端点URI
     * @param basePrefix    基础前缀
     * @param normalizedKey 规范化键路径
     * @throws IOException IO异常或创建目录失败时抛出
     */
    private void ensureParentCollections(Sardine sardine, URI endpointUri, String basePrefix, String normalizedKey)
        throws IOException {
        int lastSlash = normalizedKey.lastIndexOf('/');
        if (lastSlash <= 0) {
            return;
        }
        String parentPath = normalizedKey.substring(0, lastSlash);
        String[] segments = parentPath.split(SLASH, SPLIT_KEEP_EMPTY_LIMIT);
        StringBuilder current = new StringBuilder();
        for (String segment : segments) {
            if (segment.isEmpty()) {
                continue;
            }
            if (!current.isEmpty()) {
                current.append(SLASH);
            }
            current.append(segment);
            String dirUrl = buildResourceUrl(endpointUri, basePrefix, current.toString(), true);
            if (sardine.exists(dirUrl)) {
                continue;
            }
            try {
                sardine.createDirectory(dirUrl);
            } catch (SardineException ex) {
                if (ex.getStatusCode() != HTTP_METHOD_NOT_ALLOWED) {
                    throw ex;
                }
            }
        }
    }

    /**
     * 计算闭区间 {@code [start, end]} 的最大字节数，避免 {@code Long.MAX_VALUE} 边界溢出
     *
     * @param start 起始字节偏移（含）
     * @param end   结束字节偏移（含）
     * @return 最大允许读取字节数
     */
    private long computeMaxRangeBytes(long start, long end) {
        long diff = end - start;
        return diff == Long.MAX_VALUE ? Long.MAX_VALUE : diff + 1L;
    }

    /**
     * 构建默认 WebDAV 客户端
     * <br>
     * 上传路径传入 {@code writeTimeoutMs}，其余读/探活/列举/删除路径传入 {@code readTimeoutMs}。
     * 注意：Sardine 5.13 底层依赖 Apache HttpClient 4.5 阻塞 Socket，无独立于 {@code SO_TIMEOUT}
     * 的内核写超时参数；此处通过为上传客户端单独设置 {@code writeTimeoutMs} 保证配置生效，
     * 避免大文件落盘响应因较短的 {@code readTimeoutMs} 被误中断。
     *
     * @param config          存储配置
     * @param endpointUri     WebDAV 端点地址
     * @param socketTimeoutMs 当前操作使用的 Socket 超时时间（毫秒）
     * @return 默认 Sardine 客户端实例
     * @throws StorageException WebDAV 端点 URL 解析失败时抛出
     */
    private Sardine buildDefaultClient(StorageConfig config, URI endpointUri, int socketTimeoutMs) {
        int connectTimeoutMs = storageProperties.getConnectTimeoutMs();
        RequestConfig requestConfig = RequestConfig.custom()
            .setConnectTimeout(connectTimeoutMs)
            .setConnectionRequestTimeout(connectTimeoutMs)
            .setSocketTimeout(socketTimeoutMs)
            .build();
        HttpClientBuilder builder = HttpClientBuilder.create()
            .setDefaultRequestConfig(requestConfig);

        String username = config.getUsername();
        if (username != null && !username.isBlank()) {
            String password = config.getPassword() != null ? config.getPassword() : "";
            RangeAwareSardineImpl sardine = new RangeAwareSardineImpl(builder, username.trim(), password);
            try {
                sardine.enablePreemptiveAuthentication(endpointUri.toURL());
            } catch (IOException ex) {
                shutdownQuietly(sardine);
                throw StorageException.badRequest("WebDAV 端点 URL 解析失败");
            }
            return sardine;
        }
        return new RangeAwareSardineImpl(builder);
    }

    /**
     * 校验并解析 WebDAV 端点地址。
     *
     * @param config 存储配置
     * @return 解析后的端点 URI
     * @throws StorageException 端点地址为空、格式非法或不是合法的 HTTP/HTTPS URL 时抛出
     */
    private URI validateAndParseEndpoint(StorageConfig config) {
        if (config == null || config.getEndpoint() == null || config.getEndpoint().isBlank()) {
            throw StorageException.badRequest("WebDAV 端点地址不能为空");
        }
        URI uri;
        try {
            uri = URI.create(config.getEndpoint().trim());
        } catch (IllegalArgumentException ex) {
            throw StorageException.badRequest("WebDAV 端点地址格式非法");
        }
        String scheme = uri.getScheme() != null ? uri.getScheme().toLowerCase(Locale.ROOT) : "";
        boolean validScheme = HTTP_SCHEME.equals(scheme) || HTTPS_SCHEME.equals(scheme);
        if (!validScheme || uri.getHost() == null || uri.getHost().isBlank()) {
            throw StorageException.badRequest("WebDAV 端点地址必须为合法的 HTTP 或 HTTPS URL");
        }
        return uri;
    }

    /**
     * 构建资源URL
     *
     * @param endpointUri  端点URI
     * @param basePrefix   基础路径前缀
     * @param relativePath 相对路径
     * @param directory    是否为目录，若为true则在URL末尾追加斜杠
     * @return 构建后的资源URL
     */
    private String buildResourceUrl(URI endpointUri, String basePrefix, String relativePath, boolean directory) {
        StringBuilder url = new StringBuilder();
        url.append(endpointUri.getScheme())
            .append(SCHEME_AUTHORITY_SEPARATOR)
            .append(endpointUri.getRawAuthority());

        List<String> segments = collectPathSegments(endpointUri.getPath(), basePrefix, relativePath);
        if (segments.isEmpty()) {
            url.append(SLASH);
            return url.toString();
        }
        for (String segment : segments) {
            url.append(SLASH).append(UriUtils.encodePathSegment(segment, StandardCharsets.UTF_8));
        }
        if (directory) {
            url.append(SLASH);
        }
        return url.toString();
    }

    /**
     * 构建解码后的路径
     *
     * @param endpointUri  端点URI
     * @param basePrefix   基础路径前缀
     * @param relativePath 相对路径
     * @return 以斜杠开头的路径；无路径段时返回斜杠
     */
    private String buildDecodedPath(URI endpointUri, String basePrefix, String relativePath) {
        List<String> segments = collectPathSegments(endpointUri.getPath(), basePrefix, relativePath);
        return segments.isEmpty() ? SLASH : SLASH + String.join(SLASH, segments);
    }

    /**
     * 收集路径片段，将端点路径、基础前缀和相对路径依次追加到路径片段列表中
     *
     * @param endpointPath 端点路径
     * @param basePrefix   基础前缀
     * @param relativePath 相对路径
     * @return 按顺序收集到的路径片段列表
     */
    private List<String> collectPathSegments(String endpointPath, String basePrefix, String relativePath) {
        List<String> segments = new ArrayList<>();
        appendSegments(segments, endpointPath);
        appendSegments(segments, basePrefix);
        appendSegments(segments, relativePath);
        return segments;
    }

    /**
     * 将路径按斜杠分割，忽略空段后追加到目标列表；路径为空或空白时不做处理。
     *
     * @param target 目标列表
     * @param path   路径字符串
     */
    private void appendSegments(List<String> target, String path) {
        if (path == null || path.isBlank()) {
            return;
        }
        for (String segment : path.split(SLASH, SPLIT_KEEP_EMPTY_LIMIT)) {
            if (!segment.isEmpty()) {
                target.add(segment);
            }
        }
    }

    /**
     * extractDecodedPath方法，用于从资源中提取并解码路径
     *
     * @param resource DavResource资源对象
     * @return 解码后的路径；资源、href或原始路径为空时返回null
     */
    private String extractDecodedPath(DavResource resource) {
        if (resource == null || resource.getHref() == null) {
            return null;
        }
        String rawPath = resource.getHref().getRawPath();
        if (rawPath == null || rawPath.isEmpty()) {
            return null;
        }
        List<String> decodedSegments = new ArrayList<>();
        for (String segment : rawPath.split(SLASH, SPLIT_KEEP_EMPTY_LIMIT)) {
            if (!segment.isEmpty()) {
                decodedSegments.add(UriUtils.decode(segment, StandardCharsets.UTF_8));
            }
        }
        return decodedSegments.isEmpty() ? SLASH : SLASH + String.join(SLASH, decodedSegments);
    }

    /**
     * 获取规范化路径的父相对路径
     *
     * @param normalizedPath 规范化路径
     * @return 父相对路径；无父路径时返回空字符串
     */
    private String parentRelativePath(String normalizedPath) {
        int lastSlash = normalizedPath.lastIndexOf('/');
        return lastSlash <= 0 ? "" : normalizedPath.substring(0, lastSlash);
    }

    /**
     * 获取WebDAV存储源的配额信息，失败时回退至逻辑配额
     *
     * @param sardine            Sardine客户端
     * @param baseUrl            WebDAV基础URL
     * @param fallbackQuotaBytes 回退逻辑配额字节数
     * @return 包含配额总量和已使用量的数组，无法获取时返回回退配额
     */
    private Long[] fetchQuota(Sardine sardine, String baseUrl, Long fallbackQuotaBytes) {
        try {
            DavQuota quota = sardine.getQuota(baseUrl);
            if (quota != null) {
                long used = quota.getQuotaUsedBytes();
                long available = quota.getQuotaAvailableBytes();
                boolean hasAvailable = available >= 0L && available < Long.MAX_VALUE;
                if (hasAvailable) {
                    if (used >= 0L && available <= Long.MAX_VALUE - used) {
                        return new Long[]{used + available, used};
                    }
                    if (fallbackQuotaBytes != null) {
                        return new Long[]{fallbackQuotaBytes, Math.max(0L, fallbackQuotaBytes - available)};
                    }
                }
            }
        } catch (IOException ex) {
            log.debug("WebDAV 存储源未返回配额信息，回退至逻辑配额: {}", ex.getClass().getSimpleName());
        }
        return new Long[]{fallbackQuotaBytes, null};
    }

    /**
     * 将 IOException 转换为 StorageException。
     * 对 SardineException 根据 HTTP 状态码做特殊处理，其他异常统一转换为 unavailable。
     *
     * @param actionMessage 操作描述信息，用于日志和异常消息
     * @param ex            待转换的 IO 异常
     * @return 转换后的 StorageException
     */
    private StorageException translateException(String actionMessage, IOException ex) {
        if (ex instanceof SardineException sardineEx) {
            int status = sardineEx.getStatusCode();
            if (status == HTTP_NOT_FOUND) {
                return StorageException.notFound("目标 WebDAV 文件不存在");
            }
            if (status == HTTP_RANGE_NOT_SATISFIABLE) {
                return StorageException.badRequest("Range 字节区间超出 WebDAV 文件长度");
            }
            log.warn("{}，HTTP 状态: {}", actionMessage, status);
            return StorageException.unavailable(actionMessage + "（HTTP " + status + "）", sardineEx);
        }
        log.warn("{}，异常类型: {}", actionMessage, ex.getClass().getSimpleName());
        return StorageException.unavailable(actionMessage, ex);
    }

    /**
     * 去除ETag字符串首尾的引号
     *
     * @param etag 原始ETag字符串
     * @return 去除首尾引号后的ETag字符串；若为null、长度不足或首尾不是引号则原样返回
     */
    private String stripQuotes(String etag) {
        if (etag == null || etag.length() < MIN_QUOTED_ETAG_LENGTH) {
            return etag;
        }
        if (etag.charAt(0) == QUOTE_CHAR && etag.charAt(etag.length() - 1) == QUOTE_CHAR) {
            return etag.substring(1, etag.length() - 1);
        }
        return etag;
    }

    /**
     * 静默关闭 WebDAV 客户端连接
     *
     * @param sardine 待关闭的 Sardine 客户端，为空时直接返回
     */
    private void shutdownQuietly(Sardine sardine) {
        if (sardine == null) {
            return;
        }
        try {
            sardine.shutdown();
        } catch (IOException ex) {
            log.warn("关闭 WebDAV 客户端连接失败: {}", ex.getMessage());
        }
    }

    /**
     * 计算从指定起始纳秒时间到当前时间经过的毫秒数
     *
     * @param startNanos 起始纳秒时间戳
     * @return 经过的毫秒数，最小为0
     */
    private long elapsedMillis(long startNanos) {
        return Math.max(0L, (System.nanoTime() - startNanos) / NANOS_PER_MILLISECOND);
    }

    /**
     * Sardine 客户端创建工厂接口（测试用）
     */
    @FunctionalInterface
    interface SardineClientFactory {

        /**
         * 根据配置、端点 URI 与当前操作 Socket 超时时间创建 Sardine 客户端
         *
         * @param config          运行时 WebDAV 配置
         * @param endpointUri     校验后的端点 URI
         * @param socketTimeoutMs Socket 超时时间（毫秒）
         * @return Sardine 客户端实例
         */
        Sardine create(StorageConfig config, URI endpointUri, int socketTimeoutMs);
    }

    /**
     * 扩展 {@link SardineImpl} 以校验 HTTP Range 响应状态码的客户端实现
     * <br>
     * 仅接受 {@code 206 Partial Content}；服务端忽略 Range 返回其他 {@code 2xx}（如 {@code 200 OK}）时
     * 立即中止连接并抛出 {@link StorageException}，避免下载全量文件
     */
    private static final class RangeAwareSardineImpl extends SardineImpl {

        /**
         * 构造无认证的 Range 校验 WebDAV 客户端
         *
         * @param builder HTTP 客户端构建器
         */
        private RangeAwareSardineImpl(HttpClientBuilder builder) {
            super(builder);
        }

        /**
         * 构造带 Basic 认证的 Range 校验 WebDAV 客户端
         *
         * @param builder  HTTP 客户端构建器
         * @param username 认证用户名
         * @param password 认证密码
         */
        private RangeAwareSardineImpl(HttpClientBuilder builder, String username, String password) {
            super(builder, username, password);
        }

        /**
         * 执行带 {@code Range} 请求头的 GET 请求，仅接受 {@code 206 Partial Content}
         *
         * @param url         目标资源 URL
         * @param rangeHeader Range 请求头值
         * @return 分片响应输入流
         * @throws IOException 底层网络异常或非 2xx 响应时抛出
         */
        private InputStream getRange(String url, String rangeHeader) throws IOException {
            HttpGet get = new HttpGet(url);
            get.addHeader(HEADER_RANGE, rangeHeader);
            HttpResponse response = execute(get);
            boolean handoff = false;
            try {
                StatusLine statusLine = response.getStatusLine();
                int statusCode = statusLine != null ? statusLine.getStatusCode() : HTTP_STATUS_UNKNOWN;
                if (statusCode == HTTP_PARTIAL_CONTENT) {
                    HttpEntity entity = response.getEntity();
                    if (entity == null) {
                        return InputStream.nullInputStream();
                    }
                    InputStream stream = new ContentLengthInputStream(
                        new HttpMethodReleaseInputStream(response),
                        entity.getContentLength()
                    );
                    handoff = true;
                    return stream;
                }
                if (statusCode >= HTTP_OK && statusCode < HTTP_MULTIPLE_CHOICES) {
                    throw StorageException.unavailable("WebDAV 服务端不支持 Range 分片读取");
                }
                String reason = statusLine != null ? statusLine.getReasonPhrase() : "";
                throw new SardineException("Unexpected response", statusCode, reason);
            } finally {
                if (!handoff) {
                    abortAndCloseQuietly(get, response);
                }
            }
        }

        /**
         * 中止未移交的 HTTP GET 请求并静默关闭底层响应，避免触发全量响应体消费
         *
         * @param get      待中止的请求对象
         * @param response 待关闭的 HTTP 响应对象
         */
        private void abortAndCloseQuietly(HttpGet get, HttpResponse response) {
            get.abort();
            if (response instanceof CloseableHttpResponse closeable) {
                try {
                    closeable.close();
                } catch (IOException ex) {
                    log.debug("关闭 WebDAV Range 响应连接失败: {}", ex.getClass().getSimpleName());
                }
            }
        }
    }

    /**
     * 限制最大可读字节数的输入流包装器，用于防止服务端返回超出请求 Range 长度的字节
     */
    private static final class LimitedInputStream extends FilterInputStream {

        /**
         * 剩余允许读取的最大字节数
         */
        private long remaining;

        /**
         * 构造上界受限输入流
         *
         * @param delegate 底层输入流
         * @param maxBytes 允许读取的最大字节数
         */
        private LimitedInputStream(InputStream delegate, long maxBytes) {
            super(delegate);
            this.remaining = Math.max(0L, maxBytes);
        }

        @Override
        public int read() throws IOException {
            if (remaining <= 0L) {
                return STREAM_EOF;
            }
            int value = super.read();
            if (value != STREAM_EOF) {
                remaining--;
            }
            return value;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            Objects.checkFromIndexSize(off, len, b.length);
            if (len == 0) {
                return 0;
            }
            if (remaining <= 0L) {
                return STREAM_EOF;
            }
            int toRead = (int) Math.min(len, remaining);
            int read = super.read(b, off, toRead);
            if (read > 0) {
                remaining -= read;
            }
            return read;
        }

        @Override
        public long skip(long n) throws IOException {
            if (n <= 0L || remaining <= 0L) {
                return 0L;
            }
            long skipped = super.skip(Math.min(n, remaining));
            if (skipped > 0L) {
                remaining -= skipped;
            }
            return skipped;
        }

        @Override
        public int available() throws IOException {
            return (int) Math.min(super.available(), remaining);
        }

        @Override
        public boolean markSupported() {
            return false;
        }

        @Override
        public synchronized void mark(int readlimit) {
            // 不支持 mark/reset，避免重置后破坏 remaining 计数
        }

        @Override
        public synchronized void reset() throws IOException {
            throw new IOException("不支持 mark/reset 操作");
        }
    }

    /**
     * 流关闭时联动幂等释放底层 {@link Sardine} 连接资源的包装输入流
     */
    private static final class ClosingSardineInputStream extends FilterInputStream {

        /**
         * 底层 WebDAV 客户端实例
         */
        private final Sardine sardine;

        /**
         * 关闭状态标识（保证幂等）
         */
        private final AtomicBoolean closed = new AtomicBoolean(false);

        private ClosingSardineInputStream(InputStream delegate, Sardine sardine) {
            super(delegate);
            this.sardine = sardine;
        }

        @Override
        public void close() throws IOException {
            if (!closed.compareAndSet(false, true)) {
                return;
            }
            IOException firstError = null;
            try {
                super.close();
            } catch (IOException ex) {
                firstError = ex;
            } finally {
                try {
                    sardine.shutdown();
                } catch (IOException ex) {
                    if (firstError != null) {
                        firstError.addSuppressed(ex);
                    } else {
                        firstError = ex;
                    }
                }
            }
            if (firstError != null) {
                throw firstError;
            }
        }
    }
}
