package com.multiclouddrive.vfs.service.impl;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.multiclouddrive.common.api.ErrorCode;
import com.multiclouddrive.common.exception.BusinessException;
import com.multiclouddrive.config.StorageProperties;
import com.multiclouddrive.source.entity.StorageSource;
import com.multiclouddrive.source.mapper.StorageSourceMapper;
import com.multiclouddrive.storage.StorageAdapter;
import com.multiclouddrive.storage.StorageAdapterFactory;
import com.multiclouddrive.storage.StorageConfigCodec;
import com.multiclouddrive.storage.exception.StorageException;
import com.multiclouddrive.storage.model.HealthStatus;
import com.multiclouddrive.storage.model.StorageConfig;
import com.multiclouddrive.vfs.entity.FileObject;
import com.multiclouddrive.vfs.entity.VirtualNode;
import com.multiclouddrive.vfs.mapper.FileObjectMapper;
import com.multiclouddrive.vfs.mapper.VirtualNodeMapper;
import com.multiclouddrive.vfs.model.VfsStreamPayload;
import com.multiclouddrive.vfs.model.VirtualNodeStatus;
import com.multiclouddrive.vfs.model.VirtualNodeType;
import com.multiclouddrive.vfs.service.VfsStreamService;
import com.multiclouddrive.vfs.support.HttpRangeParser;
import com.multiclouddrive.vfs.support.HttpRangeParser.ByteRange;
import com.multiclouddrive.vfs.support.VfsMimeTypeResolver;
import com.multiclouddrive.vfs.support.VfsPathSupport;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.io.InputStream;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * VFS 流式下载与 RFC 9110 {@code Range} 在线流式预览服务实现
 *
 * <p>底层输入流均在返回 {@code StreamingResponseBody} 之前完成打开与校验，确保异常准确映射为
 * 标准 HTTP 状态码（{@code 404} / {@code 409} / {@code 416} / {@code 503}）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class VfsStreamServiceImpl implements VfsStreamService {

    /**
     * 逻辑目录祖先链最大追溯深度上限
     */
    private static final int MAX_ANCESTOR_DEPTH = 1024;

    /**
     * 内联预览时存在存储型 XSS 执行风险的 MIME 类型集合
     */
    private static final Set<String> INLINE_UNSAFE_MIME_TYPES = Set.of(
        "text/html",
        "application/xhtml+xml",
        "image/svg+xml",
        "text/xml",
        "application/xml"
    );

    /**
     * 高危内联内容强制降级后的安全响应类型
     */
    private static final String SAFE_INLINE_FALLBACK_CONTENT_TYPE = "text/plain; charset=utf-8";

    /**
     * 虚拟目录树节点 Mapper
     */
    private final VirtualNodeMapper virtualNodeMapper;

    /**
     * 物理文件对象 Mapper
     */
    private final FileObjectMapper fileObjectMapper;

    /**
     * 存储源数据访问 Mapper
     */
    private final StorageSourceMapper storageSourceMapper;

    /**
     * 存储源配置加解密编解码器
     */
    private final StorageConfigCodec storageConfigCodec;

    /**
     * 异构存储适配器工厂
     */
    private final StorageAdapterFactory storageAdapterFactory;

    /**
     * 存储适配层基础配置（提供定长流式传输缓冲区大小）
     */
    private final StorageProperties storageProperties;

    /**
     * 编程式短事务模板（仅用于读取遇到 503 时原子降级存储源状态）
     */
    private final TransactionTemplate transactionTemplate;

    /**
     * {@inheritDoc}
     */
    @Override
    public VfsStreamPayload openDownloadStream(Long nodeId, String rangeHeader) {
        return openStreamInternal(nodeId, rangeHeader, false);
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public VfsStreamPayload openPreviewStream(Long nodeId, String rangeHeader) {
        return openStreamInternal(nodeId, rangeHeader, true);
    }

    private VfsStreamPayload openStreamInternal(Long nodeId, String rangeHeader, boolean inline) {
        VfsPathSupport.validateNodeId(nodeId);
        VirtualNode node = requireActiveFileNode(nodeId);
        FileObject fileObject = requireFileObject(node.getFileObjectId());
        StorageSource source = requireReadableSource(fileObject.getStorageSourceId());

        Long rawFileSize = fileObject.getFileSize();
        if (rawFileSize == null || rawFileSize < 0L) {
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "文件元数据长度异常，请联系管理员检查");
        }
        long fileSize = rawFileSize;
        Optional<ByteRange> parsedRange = HttpRangeParser.parse(rangeHeader, fileSize);

        StorageConfig config = storageConfigCodec.decryptConfig(
            source.getId(),
            source.getSourceType(),
            source.getBasePath(),
            source.getEncryptedConfig()
        );
        StorageAdapter adapter = storageAdapterFactory.getAdapter(source.getSourceType());
        InputStream inputStream = openAdapterStream(adapter, config, source.getId(), fileObject.getObjectKey(), parsedRange);

        try {
            String contentType = resolveResponseContentType(node.getName(), fileObject.getMimeType(), inline);
            HttpStatus status = parsedRange.isPresent() ? HttpStatus.PARTIAL_CONTENT : HttpStatus.OK;
            long contentLength = parsedRange.map(ByteRange::contentLength).orElse(fileSize);
            String contentRange = parsedRange.map(ByteRange::toContentRangeHeader).orElse(null);
            int bufferSizeBytes = storageProperties.getBufferSizeBytes();

            log.debug("已打开文件流式读取: nodeId={}, sourceId={}, inline={}, status={}, length={}/{}",
                node.getId(), source.getId(), inline, status.value(), contentLength, fileSize);
            return new VfsStreamPayload(
                node.getId(),
                node.getName(),
                contentType,
                status,
                contentLength,
                fileSize,
                contentRange,
                inline,
                bufferSizeBytes,
                inputStream
            );
        } catch (RuntimeException | Error ex) {
            closeQuietly(inputStream);
            throw ex;
        }
    }

    private InputStream openAdapterStream(
        StorageAdapter adapter,
        StorageConfig config,
        Long sourceId,
        String objectKey,
        Optional<ByteRange> parsedRange
    ) {
        try {
            if (parsedRange.isPresent()) {
                ByteRange range = parsedRange.get();
                return adapter.openRangeStream(config, objectKey, range.start(), range.end());
            }
            return adapter.openStream(config, objectKey);
        } catch (StorageException ex) {
            if (ex.getErrorCode() == ErrorCode.STORAGE_UNAVAILABLE) {
                // 仅在底层连接/超时/上游 5xx 等存储源不可达异常时降级；404 单文件缺失严禁误降级
                degradeOnlineSourceQuietly(sourceId);
            }
            throw ex;
        }
    }

    private void degradeOnlineSourceQuietly(Long sourceId) {
        try {
            transactionTemplate.executeWithoutResult(status ->
                storageSourceMapper.update(
                    null,
                    new LambdaUpdateWrapper<StorageSource>()
                        .eq(StorageSource::getId, sourceId)
                        .eq(StorageSource::getHealthStatus, HealthStatus.ONLINE)
                        .set(StorageSource::getHealthStatus, HealthStatus.DEGRADED)
                        .set(StorageSource::getUpdatedAt, Instant.now().truncatedTo(ChronoUnit.MICROS))
                )
            );
            log.warn("读取文件遇到存储源不可达异常，已触发 ONLINE -> DEGRADED 降级检查: sourceId={}", sourceId);
        } catch (RuntimeException degradeEx) {
            log.error("读取异常后自动降级存储源状态失败: sourceId={}, errorType={}",
                sourceId, degradeEx.getClass().getSimpleName());
        }
    }

    private String resolveResponseContentType(String fileName, String rawMimeType, boolean inline) {
        String normalizedMime = VfsMimeTypeResolver.resolve(fileName, rawMimeType);
        if (inline && INLINE_UNSAFE_MIME_TYPES.contains(normalizedMime)) {
            return SAFE_INLINE_FALLBACK_CONTENT_TYPE;
        }
        return normalizedMime;
    }

    private VirtualNode requireActiveFileNode(Long nodeId) {
        VirtualNode node = virtualNodeMapper.selectById(nodeId);
        if (node == null || node.getStatus() != VirtualNodeStatus.ACTIVE) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "虚拟文件节点不存在或已失效");
        }
        if (node.getNodeType() != VirtualNodeType.FILE) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "目录节点不支持下载或在线预览");
        }
        Long parentId = node.getParentId();
        if (parentId != null && parentId > VfsPathSupport.ROOT_PARENT_ID) {
            List<VirtualNode> ancestors = virtualNodeMapper.selectActiveAncestors(parentId);
            if (!isValidDirectoryAncestorChain(ancestors, parentId)) {
                throw new BusinessException(ErrorCode.NOT_FOUND, "虚拟文件或其上级目录已失效");
            }
        }
        return node;
    }

    private FileObject requireFileObject(Long fileObjectId) {
        if (fileObjectId == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "文件物理元数据不存在");
        }
        FileObject fileObject = fileObjectMapper.selectById(fileObjectId);
        if (fileObject == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "文件物理元数据不存在");
        }
        return fileObject;
    }

    private StorageSource requireReadableSource(Long storageSourceId) {
        if (storageSourceId == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "文件所属存储源不存在");
        }
        StorageSource source = storageSourceMapper.selectById(storageSourceId);
        if (source == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "文件所属存储源不存在");
        }
        if (source.getHealthStatus() == HealthStatus.DISABLED) {
            throw new BusinessException(ErrorCode.CONFLICT, "文件所属存储源已停用，请先启用后再读取");
        }
        if (source.getHealthStatus() == HealthStatus.OFFLINE) {
            throw new BusinessException(ErrorCode.STORAGE_UNAVAILABLE, "文件所属存储源当前离线不可达");
        }
        return source;
    }

    private boolean isValidDirectoryAncestorChain(List<VirtualNode> ancestors, long targetDirId) {
        if (ancestors == null || ancestors.isEmpty() || ancestors.size() > MAX_ANCESTOR_DEPTH) {
            return false;
        }
        long expectedParentId = VfsPathSupport.ROOT_PARENT_ID;
        for (VirtualNode node : ancestors) {
            if (node == null
                || node.getId() == null
                || node.getStatus() != VirtualNodeStatus.ACTIVE
                || node.getNodeType() != VirtualNodeType.DIR
                || !Objects.equals(node.getParentId(), expectedParentId)) {
                return false;
            }
            expectedParentId = node.getId();
        }
        return expectedParentId == targetDirId;
    }

    private void closeQuietly(InputStream inputStream) {
        try {
            inputStream.close();
        } catch (IOException ex) {
            log.debug("异常清理时关闭文件输入流失败: {}", ex.getMessage());
        }
    }
}
