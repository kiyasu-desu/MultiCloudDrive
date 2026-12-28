package com.multiclouddrive.vfs.service.impl;

import com.multiclouddrive.common.api.ErrorCode;
import com.multiclouddrive.common.exception.BusinessException;
import com.multiclouddrive.source.entity.StorageSource;
import com.multiclouddrive.source.mapper.StorageSourceMapper;
import com.multiclouddrive.storage.StorageAdapter;
import com.multiclouddrive.storage.StorageAdapterFactory;
import com.multiclouddrive.storage.StorageConfigCodec;
import com.multiclouddrive.storage.exception.StorageException;
import com.multiclouddrive.storage.model.HealthStatus;
import com.multiclouddrive.storage.model.StorageConfig;
import com.multiclouddrive.storage.model.StorageType;
import com.multiclouddrive.vfs.dto.VfsUploadResponse;
import com.multiclouddrive.vfs.entity.FileObject;
import com.multiclouddrive.vfs.entity.VirtualNode;
import com.multiclouddrive.vfs.mapper.FileObjectMapper;
import com.multiclouddrive.vfs.mapper.VirtualNodeMapper;
import com.multiclouddrive.vfs.model.RouteDecision;
import com.multiclouddrive.vfs.model.VirtualNodeStatus;
import com.multiclouddrive.vfs.model.VirtualNodeType;
import com.multiclouddrive.vfs.service.StorageRouterService;
import com.multiclouddrive.vfs.support.FileHashSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * {@link VfsUploadServiceImpl} 单元测试，覆盖事务外物理写入、双哈希与失败补偿删除语义
 */
@ExtendWith(MockitoExtension.class)
class VfsUploadServiceImplTest {

    /**
     * NIST 0 字节标准 SHA-256 摘要值
     */
    private static final String EMPTY_SHA256 = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855";

    /**
     * 测试存储源密文配置占位符
     */
    private static final String CIPHER_CONFIG_V1 = "enc-v1-placeholder";

    /**
     * 测试物理对象键正则（纯 ASCII 日期分片 + 32 位 UUID + 可选小写 ASCII 扩展名）
     */
    private static final String OBJECT_KEY_PATTERN = "^uploads/\\d{4}/\\d{2}/\\d{2}/[0-9a-f]{32}(\\.[a-z0-9]{1,16})?$";

    /**
     * 智能路由服务模拟对象
     */
    @Mock
    private StorageRouterService storageRouterService;

    /**
     * 存储源 Mapper 模拟对象
     */
    @Mock
    private StorageSourceMapper storageSourceMapper;

    /**
     * 物理文件对象 Mapper 模拟对象
     */
    @Mock
    private FileObjectMapper fileObjectMapper;

    /**
     * 虚拟节点 Mapper 模拟对象
     */
    @Mock
    private VirtualNodeMapper virtualNodeMapper;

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
     * 被测上传服务
     */
    private VfsUploadServiceImpl uploadService;

    /**
     * 初始化被测服务与默认事务回调透传行为
     */
    @BeforeEach
    void setUp() {
        uploadService = new VfsUploadServiceImpl(
            storageRouterService,
            storageSourceMapper,
            fileObjectMapper,
            virtualNodeMapper,
            storageConfigCodec,
            storageAdapterFactory,
            transactionTemplate
        );
        lenient().when(transactionTemplate.execute(any())).thenAnswer(invocation -> {
            TransactionCallback<?> callback = invocation.getArgument(0);
            return callback.doInTransaction(mock(TransactionStatus.class));
        });
    }

    /**
     * 验证物理上传先于数据库事务执行、双哈希与 ASCII 对象键正确且容量精确累加
     */
    @Test
    void shouldUploadOutsideTransactionHashContentAndPersistMetadata() {
        byte[] content = "hello-multiclouddrive-upload".getBytes(StandardCharsets.UTF_8);
        MockMultipartFile file = new MockMultipartFile("file", "设计文档.PDF", "application/octet-stream", content);
        StorageSource source = onlineSource(10L, 1_000L, 200L, CIPHER_CONFIG_V1);
        StorageConfig config = StorageConfig.builder().basePath("/tmp/root").build();
        RouteDecision decision = new RouteDecision(source, 0.82d, 0.8d, 120, Boolean.TRUE, 2);

        when(virtualNodeMapper.selectActiveByParentIdAndName(0L, "设计文档.PDF")).thenReturn(null);
        when(storageRouterService.selectTargetSource(content.length, null)).thenReturn(decision);
        when(storageConfigCodec.decryptConfig(10L, StorageType.LOCAL, "/", CIPHER_CONFIG_V1)).thenReturn(config);
        when(storageAdapterFactory.getAdapter(StorageType.LOCAL)).thenReturn(storageAdapter);
        consumeUploadStream(content);
        when(storageSourceMapper.selectByIdForUpdate(10L)).thenReturn(source);
        when(fileObjectMapper.insert(any(FileObject.class))).thenAnswer(inv -> {
            FileObject fo = inv.getArgument(0);
            fo.setId(55L);
            return 1;
        });
        when(virtualNodeMapper.insert(any(VirtualNode.class))).thenAnswer(inv -> {
            VirtualNode vn = inv.getArgument(0);
            vn.setId(88L);
            return 1;
        });
        when(storageSourceMapper.incrementUsedBytes(eq(10L), eq((long) content.length), any(Instant.class)))
            .thenReturn(1);

        VfsUploadResponse response = uploadService.uploadFile(null, file, null);

        InOrder order = inOrder(storageAdapter, transactionTemplate);
        order.verify(storageAdapter).upload(eq(config), anyString(), any(InputStream.class), eq((long) content.length));
        order.verify(transactionTemplate).execute(any());

        ArgumentCaptor<FileObject> foCaptor = ArgumentCaptor.forClass(FileObject.class);
        verify(fileObjectMapper).insert(foCaptor.capture());
        FileObject saved = foCaptor.getValue();
        assertThat(saved.getObjectKey()).matches(OBJECT_KEY_PATTERN).endsWith(".pdf");
        assertThat(saved.getMimeType()).isEqualTo("application/pdf");
        assertThat(saved.getFileSize()).isEqualTo(content.length);
        assertThat(saved.getQuickHash()).isEqualTo(FileHashSupport.computeQuickHashFromBytes(content));
        assertThat(saved.getRefCount()).isEqualTo(1);

        assertThat(response.autoRouted()).isTrue();
        assertThat(response.routeScore()).isEqualTo(0.82d);
        assertThat(response.node().id()).isEqualTo(88L);
        assertThat(response.node().logicalPath()).isEqualTo("/设计文档.PDF");
        assertThat(response.node().storageSourceId()).isEqualTo(10L);
        verify(storageAdapter, never()).delete(any(), any());
    }

    /**
     * 验证合法 0 字节文件允许上传、生成空串 SHA-256 且不无谓调用容量累加
     */
    @Test
    void shouldAllowZeroByteFileWithoutIncrementingUsedBytes() {
        byte[] empty = new byte[0];
        MockMultipartFile file = new MockMultipartFile("file", "empty.txt", "text/plain", empty);
        StorageSource source = onlineSource(11L, 100L, 100L, CIPHER_CONFIG_V1);
        StorageConfig config = StorageConfig.builder().basePath("/tmp/root").build();
        RouteDecision decision = new RouteDecision(source, 0.45d, 0.0d, 100, Boolean.FALSE, 1);

        when(virtualNodeMapper.selectActiveByParentIdAndName(0L, "empty.txt")).thenReturn(null);
        when(storageRouterService.selectTargetSource(0L, 11L)).thenReturn(decision);
        when(storageConfigCodec.decryptConfig(11L, StorageType.LOCAL, "/", CIPHER_CONFIG_V1)).thenReturn(config);
        when(storageAdapterFactory.getAdapter(StorageType.LOCAL)).thenReturn(storageAdapter);
        consumeUploadStream(empty);
        when(storageSourceMapper.selectByIdForUpdate(11L)).thenReturn(source);
        when(fileObjectMapper.insert(any(FileObject.class))).thenAnswer(inv -> {
            FileObject fo = inv.getArgument(0);
            fo.setId(60L);
            return 1;
        });
        when(virtualNodeMapper.insert(any(VirtualNode.class))).thenAnswer(inv -> {
            VirtualNode vn = inv.getArgument(0);
            vn.setId(90L);
            return 1;
        });

        VfsUploadResponse response = uploadService.uploadFile(0L, file, 11L);

        assertThat(response.autoRouted()).isFalse();
        assertThat(response.node().fileSize()).isZero();
        ArgumentCaptor<FileObject> foCaptor = ArgumentCaptor.forClass(FileObject.class);
        verify(fileObjectMapper).insert(foCaptor.capture());
        assertThat(foCaptor.getValue().getSha256()).isEqualTo(EMPTY_SHA256);
        verify(storageSourceMapper, never()).incrementUsedBytes(anyLong(), anyLong(), any());
    }

    /**
     * 验证前置校验失败（空文件、非法文件名、父目录失效/非目录、同级重名）零外部适配器调用
     */
    @Test
    void shouldFailFastBeforePhysicalUploadOnInvalidRequests() {
        assertThatThrownBy(() -> uploadService.uploadFile(0L, null, null))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(ErrorCode.BAD_REQUEST);

        MockMultipartFile blankName = new MockMultipartFile("file", "   ", "text/plain", new byte[]{1});
        assertThatThrownBy(() -> uploadService.uploadFile(0L, blankName, null))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(ErrorCode.BAD_REQUEST);

        MockMultipartFile traversalName = new MockMultipartFile("file", "../evil.txt", "text/plain", new byte[]{1});
        assertThatThrownBy(() -> uploadService.uploadFile(0L, traversalName, null))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(ErrorCode.BAD_REQUEST);

        MockMultipartFile validFile = new MockMultipartFile("file", "a.txt", "text/plain", new byte[]{1});
        when(virtualNodeMapper.selectActiveAncestors(5L)).thenReturn(List.of());
        assertThatThrownBy(() -> uploadService.uploadFile(5L, validFile, null))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(ErrorCode.NOT_FOUND);

        VirtualNode fileParent = node(6L, 0L, VirtualNodeType.FILE, "not-dir", "/not-dir");
        when(virtualNodeMapper.selectActiveAncestors(6L)).thenReturn(List.of(fileParent));
        assertThatThrownBy(() -> uploadService.uploadFile(6L, validFile, null))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(ErrorCode.BAD_REQUEST);

        when(virtualNodeMapper.selectActiveByParentIdAndName(0L, "a.txt"))
            .thenReturn(node(7L, 0L, VirtualNodeType.FILE, "a.txt", "/a.txt"));
        assertThatThrownBy(() -> uploadService.uploadFile(0L, validFile, null))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(ErrorCode.CONFLICT);

        verifyNoInteractions(storageRouterService, storageAdapterFactory, storageAdapter, transactionTemplate);
    }

    /**
     * 验证物理上传异常不触发事务与补偿删除
     */
    @Test
    void shouldNotEnterTransactionOrCompensateWhenPhysicalUploadFails() {
        MockMultipartFile file = new MockMultipartFile("file", "fail.bin", "application/octet-stream", new byte[]{1, 2, 3});
        StorageSource source = onlineSource(12L, 1_000L, 0L, CIPHER_CONFIG_V1);
        StorageConfig config = StorageConfig.builder().basePath("/tmp/root").build();

        when(storageRouterService.selectTargetSource(3L, null))
            .thenReturn(new RouteDecision(source, 0.7d, 1.0d, 100, Boolean.TRUE, 1));
        when(storageConfigCodec.decryptConfig(12L, StorageType.LOCAL, "/", CIPHER_CONFIG_V1)).thenReturn(config);
        when(storageAdapterFactory.getAdapter(StorageType.LOCAL)).thenReturn(storageAdapter);
        doThrow(StorageException.unavailable("磁盘不可写"))
            .when(storageAdapter).upload(eq(config), anyString(), any(InputStream.class), eq(3L));

        assertThatThrownBy(() -> uploadService.uploadFile(0L, file, null))
            .isInstanceOf(StorageException.class)
            .extracting(ex -> ((StorageException) ex).getErrorCode())
            .isEqualTo(ErrorCode.STORAGE_UNAVAILABLE);

        verifyNoInteractions(transactionTemplate);
        verify(storageAdapter, never()).delete(any(), any());
    }

    /**
     * 验证流实际读取字节数与声明大小不符时触发物理对象补偿删除并返回 400
     */
    @Test
    void shouldCompensateDeleteWhenActualBytesMismatchDeclaredSize() {
        MockMultipartFile file = new MockMultipartFile("file", "short.bin", "application/octet-stream", new byte[]{1, 2, 3, 4});
        StorageSource source = onlineSource(13L, 1_000L, 0L, CIPHER_CONFIG_V1);
        StorageConfig config = StorageConfig.builder().basePath("/tmp/root").build();
        AtomicReference<String> uploadedKey = new AtomicReference<>();

        when(storageRouterService.selectTargetSource(4L, null))
            .thenReturn(new RouteDecision(source, 0.7d, 1.0d, 100, Boolean.TRUE, 1));
        when(storageConfigCodec.decryptConfig(13L, StorageType.LOCAL, "/", CIPHER_CONFIG_V1)).thenReturn(config);
        when(storageAdapterFactory.getAdapter(StorageType.LOCAL)).thenReturn(storageAdapter);
        doAnswer(inv -> {
            uploadedKey.set(inv.getArgument(1));
            InputStream in = inv.getArgument(2);
            // 仅读取 2 字节，模拟字节数不一致
            in.read(new byte[2]);
            return null;
        }).when(storageAdapter).upload(eq(config), anyString(), any(InputStream.class), eq(4L));

        assertThatThrownBy(() -> uploadService.uploadFile(0L, file, null))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(ErrorCode.BAD_REQUEST);

        verify(storageAdapter).delete(config, uploadedKey.get());
        verifyNoInteractions(transactionTemplate);
    }

    /**
     * 验证数据库唯一键冲突、存储源被删/变更/离线/容量耗尽及父目录失效均使用上传快照补偿删除
     */
    @Test
    void shouldCompensateDeleteOnAllInTransactionFailures() {
        StorageConfig config = StorageConfig.builder().basePath("/tmp/root").build();
        StorageSource snapshotSource = onlineSource(20L, 1_000L, 100L, CIPHER_CONFIG_V1);
        MockMultipartFile file = new MockMultipartFile("file", "dup.bin", "application/octet-stream", new byte[]{1, 2, 3});

        prepareUploadSuccessPath(snapshotSource, config, new byte[]{1, 2, 3});
        // 1. 源被删除
        when(storageSourceMapper.selectByIdForUpdate(20L)).thenReturn(null);
        assertUploadErrorAndCompensate(file, config, ErrorCode.NOT_FOUND);

        // 2. 源配置变更
        StorageSource changedConfig = onlineSource(20L, 1_000L, 100L, "enc-v2-changed");
        when(storageSourceMapper.selectByIdForUpdate(20L)).thenReturn(changedConfig);
        assertUploadErrorAndCompensate(file, config, ErrorCode.CONFLICT);

        // 3. 源变为 OFFLINE
        StorageSource offline = onlineSource(20L, 1_000L, 100L, CIPHER_CONFIG_V1);
        offline.setHealthStatus(HealthStatus.OFFLINE);
        when(storageSourceMapper.selectByIdForUpdate(20L)).thenReturn(offline);
        assertUploadErrorAndCompensate(file, config, ErrorCode.STORAGE_UNAVAILABLE);

        // 4. 源变为 DISABLED
        StorageSource disabled = onlineSource(20L, 1_000L, 100L, CIPHER_CONFIG_V1);
        disabled.setHealthStatus(HealthStatus.DISABLED);
        when(storageSourceMapper.selectByIdForUpdate(20L)).thenReturn(disabled);
        assertUploadErrorAndCompensate(file, config, ErrorCode.CONFLICT);

        // 5. 并发导致剩余容量不足
        StorageSource full = onlineSource(20L, 1_000L, 999L, CIPHER_CONFIG_V1);
        when(storageSourceMapper.selectByIdForUpdate(20L)).thenReturn(full);
        assertUploadErrorAndCompensate(file, config, ErrorCode.CONFLICT);

        // 6. 父目录在上传期间被删除
        when(storageSourceMapper.selectByIdForUpdate(20L)).thenReturn(snapshotSource);
        when(virtualNodeMapper.selectActiveAncestors(3L))
            .thenReturn(List.of(node(3L, 0L, VirtualNodeType.DIR, "docs", "/docs")));
        when(virtualNodeMapper.selectActiveAncestorsForShare(3L)).thenReturn(List.of());
        assertThatThrownBy(() -> uploadService.uploadFile(3L, file, null))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(ErrorCode.NOT_FOUND);

        // 7. 并发唯一键冲突 23505
        when(fileObjectMapper.insert(any(FileObject.class))).thenReturn(1);
        when(virtualNodeMapper.insert(any(VirtualNode.class)))
            .thenThrow(new DataIntegrityViolationException("dup", new SQLException("duplicate key", "23505")));
        assertUploadErrorAndCompensate(file, config, ErrorCode.CONFLICT);
    }

    /**
     * 验证补偿删除自身抛异常时不会掩盖主异常，而是挂载至 suppressed 异常链
     */
    @Test
    void shouldNotMaskPrimaryExceptionWhenCompensationDeleteFails() {
        byte[] content = new byte[]{9, 8, 7};
        MockMultipartFile file = new MockMultipartFile("file", "err.bin", "application/octet-stream", content);
        StorageSource source = onlineSource(30L, 1_000L, 0L, CIPHER_CONFIG_V1);
        StorageConfig config = StorageConfig.builder().basePath("/tmp/root").build();

        prepareUploadSuccessPath(source, config, content);
        when(storageSourceMapper.selectByIdForUpdate(30L)).thenReturn(null);
        StorageException deleteFailure = StorageException.unavailable("删除远端临时对象失败");
        doThrow(deleteFailure).when(storageAdapter).delete(eq(config), anyString());

        assertThatThrownBy(() -> uploadService.uploadFile(0L, file, null))
            .isInstanceOf(BusinessException.class)
            .satisfies(primary -> {
                assertThat(((BusinessException) primary).getErrorCode()).isEqualTo(ErrorCode.NOT_FOUND);
                assertThat(primary.getSuppressed()).containsExactly(deleteFailure);
            });
    }

    private void prepareUploadSuccessPath(StorageSource source, StorageConfig config, byte[] content) {
        when(storageRouterService.selectTargetSource(content.length, null))
            .thenReturn(new RouteDecision(source, 0.75d, 0.9d, 100, Boolean.TRUE, 1));
        when(storageConfigCodec.decryptConfig(source.getId(), StorageType.LOCAL, "/", CIPHER_CONFIG_V1))
            .thenReturn(config);
        when(storageAdapterFactory.getAdapter(StorageType.LOCAL)).thenReturn(storageAdapter);
        consumeUploadStream(content);
    }

    private void assertUploadErrorAndCompensate(MockMultipartFile file, StorageConfig config, ErrorCode expectedCode) {
        assertThatThrownBy(() -> uploadService.uploadFile(0L, file, null))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(expectedCode);
        verify(storageAdapter, org.mockito.Mockito.atLeastOnce()).delete(eq(config), anyString());
    }

    private void consumeUploadStream(byte[] expectedContent) {
        doAnswer(inv -> {
            InputStream in = inv.getArgument(2);
            byte[] readBytes = in.readAllBytes();
            assertThat(readBytes).isEqualTo(expectedContent);
            return null;
        }).when(storageAdapter).upload(any(), anyString(), any(InputStream.class), anyLong());
    }

    private StorageSource onlineSource(Long id, long totalBytes, long usedBytes, String cipherConfig) {
        StorageSource source = new StorageSource();
        source.setId(id);
        source.setName("src-" + id);
        source.setSourceType(StorageType.LOCAL);
        source.setBasePath("/");
        source.setEncryptedConfig(cipherConfig);
        source.setTotalBytes(totalBytes);
        source.setUsedBytes(usedBytes);
        source.setPriorityWeight(60);
        source.setHealthStatus(HealthStatus.ONLINE);
        source.setLastLatencyMs(100);
        return source;
    }

    private VirtualNode node(Long id, Long parentId, VirtualNodeType type, String name, String path) {
        VirtualNode node = new VirtualNode();
        node.setId(id);
        node.setParentId(parentId);
        node.setNodeType(type);
        node.setName(name);
        node.setLogicalPath(path);
        node.setStatus(VirtualNodeStatus.ACTIVE);
        return node;
    }
}
