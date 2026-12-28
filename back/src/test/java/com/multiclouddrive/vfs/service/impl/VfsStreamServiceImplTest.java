package com.multiclouddrive.vfs.service.impl;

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
import com.multiclouddrive.storage.model.StorageType;
import com.multiclouddrive.vfs.entity.FileObject;
import com.multiclouddrive.vfs.entity.VirtualNode;
import com.multiclouddrive.vfs.exception.RangeNotSatisfiableException;
import com.multiclouddrive.vfs.mapper.FileObjectMapper;
import com.multiclouddrive.vfs.mapper.VirtualNodeMapper;
import com.multiclouddrive.vfs.model.VfsStreamPayload;
import com.multiclouddrive.vfs.model.VirtualNodeStatus;
import com.multiclouddrive.vfs.model.VirtualNodeType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.ByteArrayInputStream;
import java.util.List;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * {@link VfsStreamServiceImpl} 单元测试
 */
@ExtendWith(MockitoExtension.class)
class VfsStreamServiceImplTest {

    /**
     * 测试密文占位符
     */
    private static final String CIPHER_PLACEHOLDER = "enc-placeholder";

    /**
     * 虚拟节点 Mapper 模拟对象
     */
    @Mock
    private VirtualNodeMapper virtualNodeMapper;

    /**
     * 物理文件对象 Mapper 模拟对象
     */
    @Mock
    private FileObjectMapper fileObjectMapper;

    /**
     * 存储源 Mapper 模拟对象
     */
    @Mock
    private StorageSourceMapper storageSourceMapper;

    /**
     * 配置编解码器模拟对象
     */
    @Mock
    private StorageConfigCodec storageConfigCodec;

    /**
     * 存储适配器工厂模拟对象
     */
    @Mock
    private StorageAdapterFactory storageAdapterFactory;

    /**
     * 存储适配器模拟对象
     */
    @Mock
    private StorageAdapter storageAdapter;

    /**
     * 编程式短事务模板模拟对象
     */
    @Mock
    private TransactionTemplate transactionTemplate;

    /**
     * 存储配置属性
     */
    private StorageProperties storageProperties;

    /**
     * 被测流式下载与预览服务
     */
    private VfsStreamServiceImpl streamService;

    /**
     * 初始化被测服务与默认短事务透传行为
     */
    @BeforeEach
    void setUp() {
        storageProperties = new StorageProperties();
        streamService = new VfsStreamServiceImpl(
            virtualNodeMapper,
            fileObjectMapper,
            storageSourceMapper,
            storageConfigCodec,
            storageAdapterFactory,
            storageProperties,
            transactionTemplate
        );
        lenient().doAnswer(inv -> {
            Consumer<TransactionStatus> action = inv.getArgument(0);
            action.accept(mock(TransactionStatus.class));
            return null;
        }).when(transactionTemplate).executeWithoutResult(any());
    }

    /**
     * 验证全量下载（200）与分片预览（206）正确路由至底层适配器并回填响应元数据
     */
    @Test
    void shouldRouteFullDownloadAndPartialPreviewStreamsProperly() {
        StorageConfig config = prepareFileGraph(1L, "demo.pdf", "application/pdf", 1_000L, HealthStatus.ONLINE);
        ByteArrayInputStream fullStream = new ByteArrayInputStream(new byte[10]);
        ByteArrayInputStream rangeStream = new ByteArrayInputStream(new byte[5]);
        when(storageAdapter.openStream(config, "uploads/demo.pdf")).thenReturn(fullStream);
        when(storageAdapter.openRangeStream(config, "uploads/demo.pdf", 10L, 99L)).thenReturn(rangeStream);

        VfsStreamPayload download = streamService.openDownloadStream(1L, null);
        assertThat(download.httpStatus()).isEqualTo(HttpStatus.OK);
        assertThat(download.inline()).isFalse();
        assertThat(download.contentLength()).isEqualTo(1_000L);
        assertThat(download.contentRange()).isNull();
        assertThat(download.contentType()).isEqualTo("application/pdf");
        assertThat(download.bufferSizeBytes()).isEqualTo(StorageProperties.DEFAULT_BUFFER_SIZE_BYTES);
        assertThat(download.inputStream()).isSameAs(fullStream);

        VfsStreamPayload preview = streamService.openPreviewStream(1L, "bytes=10-99");
        assertThat(preview.httpStatus()).isEqualTo(HttpStatus.PARTIAL_CONTENT);
        assertThat(preview.inline()).isTrue();
        assertThat(preview.contentLength()).isEqualTo(90L);
        assertThat(preview.contentRange()).isEqualTo("bytes 10-99/1000");
        assertThat(preview.inputStream()).isSameAs(rangeStream);
    }

    /**
     * 验证 0 字节文件无 Range 走 {@code openStream} 返回 200，带 Range 抛出 416 且零适配器调用
     */
    @Test
    void shouldHandleZeroByteFileCleanlyForFullAndRangeRequests() {
        StorageConfig config = prepareFileGraph(2L, "empty.txt", "text/plain", 0L, HealthStatus.ONLINE);
        when(storageAdapter.openStream(config, "uploads/empty.txt")).thenReturn(new ByteArrayInputStream(new byte[0]));

        VfsStreamPayload payload = streamService.openPreviewStream(2L, null);
        assertThat(payload.httpStatus()).isEqualTo(HttpStatus.OK);
        assertThat(payload.contentLength()).isZero();
        assertThat(payload.totalSize()).isZero();
        verify(storageAdapter, never()).openRangeStream(any(), any(), any(Long.class), any(Long.class));

        assertThatThrownBy(() -> streamService.openPreviewStream(2L, "bytes=0-0"))
            .isInstanceOf(RangeNotSatisfiableException.class)
            .satisfies(ex -> assertThat(((RangeNotSatisfiableException) ex).toContentRangeHeader())
                .isEqualTo("bytes */0"));
    }

    /**
     * 验证高危可执行 MIME 在内联预览时强制降级为 {@code text/plain; charset=utf-8}，下载保持原 MIME
     *
     * @param unsafeMime 高危内联 MIME 类型
     */
    @ParameterizedTest
    @ValueSource(strings = {"text/html", "application/xhtml+xml", "image/svg+xml", "text/xml", "application/xml"})
    void shouldDowngradeUnsafeInlineMimeTypesAndPreserveForDownload(String unsafeMime) {
        StorageConfig config = prepareFileGraph(3L, "payload.dat", unsafeMime, 128L, HealthStatus.ONLINE);
        when(storageAdapter.openStream(config, "uploads/payload.dat"))
            .thenAnswer(inv -> new ByteArrayInputStream(new byte[1]));

        VfsStreamPayload preview = streamService.openPreviewStream(3L, null);
        VfsStreamPayload download = streamService.openDownloadStream(3L, null);

        assertThat(preview.contentType()).isEqualTo("text/plain; charset=utf-8");
        assertThat(download.contentType()).isEqualTo(unsafeMime);
    }

    /**
     * 验证底层返回 503 {@code STORAGE_UNAVAILABLE} 时触发独立短事务将 ONLINE 存储源降级为 DEGRADED
     */
    @Test
    void shouldDegradeOnlineSourceOnStorageUnavailableError() {
        StorageConfig config = prepareFileGraph(4L, "video.mp4", "video/mp4", 512L, HealthStatus.ONLINE);
        when(storageAdapter.openStream(config, "uploads/video.mp4"))
            .thenThrow(StorageException.unavailable("存储挂载目录不可达"));

        assertThatThrownBy(() -> streamService.openPreviewStream(4L, null))
            .isInstanceOf(StorageException.class)
            .extracting(ex -> ((StorageException) ex).getErrorCode())
            .isEqualTo(ErrorCode.STORAGE_UNAVAILABLE);

        verify(transactionTemplate).executeWithoutResult(any());
        verify(storageSourceMapper).update(isNull(), any());
    }

    /**
     * 验证远端单文件缺失（404）严禁误降级整个存储源
     */
    @Test
    void shouldNotDegradeSourceWhenRemoteObjectIsMissing404() {
        StorageConfig config = prepareFileGraph(5L, "gone.png", "image/png", 512L, HealthStatus.ONLINE);
        when(storageAdapter.openStream(config, "uploads/gone.png"))
            .thenThrow(StorageException.notFound("远端文件已被外部删除"));

        assertThatThrownBy(() -> streamService.openPreviewStream(5L, null))
            .isInstanceOf(StorageException.class)
            .extracting(ex -> ((StorageException) ex).getErrorCode())
            .isEqualTo(ErrorCode.NOT_FOUND);

        verifyNoInteractions(transactionTemplate);
        verify(storageSourceMapper, never()).update(any(), any());
    }

    /**
     * 验证目录节点、失效节点、断裂祖先链以及 DISABLED / OFFLINE 存储源拦截准确
     */
    @Test
    void shouldRejectInvalidNodesAndUnreadableSources() {
        when(virtualNodeMapper.selectById(99L)).thenReturn(null);
        assertThatThrownBy(() -> streamService.openDownloadStream(99L, null))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(ErrorCode.NOT_FOUND);

        VirtualNode dirNode = new VirtualNode();
        dirNode.setId(10L);
        dirNode.setParentId(0L);
        dirNode.setNodeType(VirtualNodeType.DIR);
        dirNode.setStatus(VirtualNodeStatus.ACTIVE);
        when(virtualNodeMapper.selectById(10L)).thenReturn(dirNode);
        assertThatThrownBy(() -> streamService.openDownloadStream(10L, null))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(ErrorCode.BAD_REQUEST);

        VirtualNode orphanFile = new VirtualNode();
        orphanFile.setId(11L);
        orphanFile.setParentId(2L);
        orphanFile.setNodeType(VirtualNodeType.FILE);
        orphanFile.setStatus(VirtualNodeStatus.ACTIVE);
        when(virtualNodeMapper.selectById(11L)).thenReturn(orphanFile);
        when(virtualNodeMapper.selectActiveAncestors(2L)).thenReturn(List.of());
        assertThatThrownBy(() -> streamService.openPreviewStream(11L, null))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(ErrorCode.NOT_FOUND);

        prepareFileObjectAndSource(12L, "dis.txt", 10L, HealthStatus.DISABLED);
        assertThatThrownBy(() -> streamService.openDownloadStream(12L, null))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(ErrorCode.CONFLICT);

        prepareFileObjectAndSource(13L, "off.txt", 10L, HealthStatus.OFFLINE);
        assertThatThrownBy(() -> streamService.openDownloadStream(13L, null))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(ErrorCode.STORAGE_UNAVAILABLE);

        verifyNoInteractions(storageAdapterFactory, storageAdapter);
    }

    private StorageConfig prepareFileGraph(
        Long nodeId,
        String fileName,
        String mimeType,
        long fileSize,
        HealthStatus healthStatus
    ) {
        prepareFileObjectAndSource(nodeId, fileName, fileSize, healthStatus, mimeType);
        StorageConfig config = StorageConfig.builder().basePath("/tmp/root").build();
        when(storageConfigCodec.decryptConfig(100L + nodeId, StorageType.LOCAL, "/", CIPHER_PLACEHOLDER))
            .thenReturn(config);
        when(storageAdapterFactory.getAdapter(StorageType.LOCAL)).thenReturn(storageAdapter);
        return config;
    }

    private void prepareFileObjectAndSource(Long nodeId, String fileName, long fileSize, HealthStatus healthStatus) {
        prepareFileObjectAndSource(nodeId, fileName, fileSize, healthStatus, "text/plain");
    }

    private void prepareFileObjectAndSource(
        Long nodeId,
        String fileName,
        long fileSize,
        HealthStatus healthStatus,
        String mimeType
    ) {
        long fileObjectId = 200L + nodeId;
        long sourceId = 100L + nodeId;

        VirtualNode node = new VirtualNode();
        node.setId(nodeId);
        node.setParentId(0L);
        node.setNodeType(VirtualNodeType.FILE);
        node.setName(fileName);
        node.setLogicalPath("/" + fileName);
        node.setFileObjectId(fileObjectId);
        node.setStatus(VirtualNodeStatus.ACTIVE);
        when(virtualNodeMapper.selectById(nodeId)).thenReturn(node);

        FileObject fileObject = new FileObject();
        fileObject.setId(fileObjectId);
        fileObject.setStorageSourceId(sourceId);
        fileObject.setObjectKey("uploads/" + fileName);
        fileObject.setFileSize(fileSize);
        fileObject.setMimeType(mimeType);
        when(fileObjectMapper.selectById(fileObjectId)).thenReturn(fileObject);

        StorageSource source = new StorageSource();
        source.setId(sourceId);
        source.setName("src-" + sourceId);
        source.setSourceType(StorageType.LOCAL);
        source.setBasePath("/");
        source.setEncryptedConfig(CIPHER_PLACEHOLDER);
        source.setHealthStatus(healthStatus);
        when(storageSourceMapper.selectById(sourceId)).thenReturn(source);
    }
}
