package com.multiclouddrive.source.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.multiclouddrive.common.api.ErrorCode;
import com.multiclouddrive.common.exception.BusinessException;
import com.multiclouddrive.source.dto.StorageScanRequest;
import com.multiclouddrive.source.dto.StorageScanRequest.ConflictStrategy;
import com.multiclouddrive.source.dto.StorageScanResponse;
import com.multiclouddrive.source.entity.StorageSource;
import com.multiclouddrive.source.mapper.StorageSourceMapper;
import com.multiclouddrive.storage.StorageAdapter;
import com.multiclouddrive.storage.StorageAdapterFactory;
import com.multiclouddrive.storage.StorageConfigCodec;
import com.multiclouddrive.storage.model.HealthStatus;
import com.multiclouddrive.storage.model.RemoteEntry;
import com.multiclouddrive.storage.model.StorageConfig;
import com.multiclouddrive.storage.model.StorageType;
import com.multiclouddrive.vfs.entity.FileObject;
import com.multiclouddrive.vfs.entity.VirtualNode;
import com.multiclouddrive.vfs.mapper.FileObjectMapper;
import com.multiclouddrive.vfs.mapper.VirtualNodeMapper;
import com.multiclouddrive.vfs.model.VirtualNodeStatus;
import com.multiclouddrive.vfs.model.VirtualNodeType;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link StorageScanServiceImpl} 单元测试
 */
@ExtendWith(MockitoExtension.class)
class StorageScanServiceImplTest {

    /**
     * 测试存储源密文占位符
     */
    private static final String CIPHER_V1 = "v1:cipher-v1";

    /**
     * 测试存储源变更后密文占位符
     */
    private static final String CIPHER_V2 = "v1:cipher-v2";

    /**
     * 模拟存储源 Mapper
     */
    @Mock
    private StorageSourceMapper storageSourceMapper;

    /**
     * 模拟物理文件对象 Mapper
     */
    @Mock
    private FileObjectMapper fileObjectMapper;

    /**
     * 模拟虚拟节点 Mapper
     */
    @Mock
    private VirtualNodeMapper virtualNodeMapper;

    /**
     * 模拟配置编解码器
     */
    @Mock
    private StorageConfigCodec storageConfigCodec;

    /**
     * 模拟存储适配器工厂
     */
    @Mock
    private StorageAdapterFactory storageAdapterFactory;

    /**
     * 模拟存储适配器
     */
    @Mock
    private StorageAdapter storageAdapter;

    /**
     * 模拟编程式事务模板
     */
    @Mock
    private TransactionTemplate transactionTemplate;

    /**
     * 被测存量扫描服务
     */
    private StorageScanServiceImpl service;

    /**
     * 初始化 MyBatis-Plus 实体 Lambda 缓存，保证单测独立可运行
     */
    @BeforeAll
    static void initMybatisPlusTableInfo() {
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, StorageSource.class);
        TableInfoHelper.initTableInfo(assistant, FileObject.class);
        TableInfoHelper.initTableInfo(assistant, VirtualNode.class);
    }

    /**
     * 初始化测试服务与事务模板直通行为
     */
    @BeforeEach
    void setUp() {
        service = new StorageScanServiceImpl(
            storageSourceMapper,
            fileObjectMapper,
            virtualNodeMapper,
            storageConfigCodec,
            storageAdapterFactory,
            transactionTemplate
        );
        lenient().when(transactionTemplate.execute(any())).thenAnswer(invocation -> {
            TransactionCallback<?> callback = invocation.getArgument(0);
            return callback.doInTransaction(new SimpleTransactionStatus());
        });
        lenient().doAnswer(invocation -> {
            Consumer<TransactionStatus> action = invocation.getArgument(0);
            action.accept(new SimpleTransactionStatus());
            return null;
        }).when(transactionTemplate).executeWithoutResult(any());
    }

    /**
     * 验证 S3 存量扫描可新建目录、幂等跳过已存在对象、补全 MIME、留空哈希并刷新已用容量
     */
    @Test
    void shouldScanImportFilesCreateDirsEnrichMimeAndRefreshS3UsedBytes() {
        StorageSource source = buildSource(1L, StorageType.S3, HealthStatus.ONLINE, CIPHER_V1, 0L, null);
        StorageConfig config = buildConfig(1L, StorageType.S3);
        stubSourceReady(source, config);
        when(storageAdapter.listObjects(config, "")).thenReturn(List.of(
            new RemoteEntry("docs/2026/readme.md", 120L, null, "application/octet-stream", null),
            new RemoteEntry("docs/2026/existing.txt", 50L, null, "text/plain", null)
        ));
        when(fileObjectMapper.selectObjectKeysByStorageSourceId(1L)).thenReturn(List.of("docs/2026/existing.txt"));
        when(fileObjectMapper.sumFileSizeByStorageSourceId(1L)).thenReturn(170L);
        stubAutoIncrementIds();

        StorageScanResponse resp = service.scanSource(1L, null);

        assertThat(resp.scannedTotal()).isEqualTo(2);
        assertThat(resp.importedFiles()).isEqualTo(1);
        assertThat(resp.createdDirectories()).isEqualTo(2);
        assertThat(resp.skippedExisting()).isEqualTo(1);
        assertThat(resp.skippedConflict()).isZero();
        assertThat(resp.failedCount()).isZero();
        assertThat(resp.importedBytes()).isEqualTo(120L);

        ArgumentCaptor<FileObject> fileCaptor = ArgumentCaptor.forClass(FileObject.class);
        verify(fileObjectMapper).insert(fileCaptor.capture());
        FileObject inserted = fileCaptor.getValue();
        assertThat(inserted.getObjectKey()).isEqualTo("docs/2026/readme.md");
        assertThat(inserted.getMimeType()).isEqualTo("text/markdown");
        assertThat(inserted.getQuickHash()).isNull();
        assertThat(inserted.getSha256()).isNull();
        assertThat(inserted.getRefCount()).isEqualTo(1);

        verify(storageSourceMapper).update(isNull(), any());
    }

    /**
     * 验证 AUTO_RENAME（含点文件与目录/文件碰撞）与 SKIP 冲突策略
     */
    @Test
    void shouldHandleAutoRenameAndSkipConflictStrategiesIncludingDotfileAndDirFileCollision() {
        StorageSource source = buildSource(2L, StorageType.S3, HealthStatus.ONLINE, CIPHER_V1, 0L, null);
        StorageConfig config = buildConfig(2L, StorageType.S3);
        stubSourceReady(source, config);
        when(fileObjectMapper.selectObjectKeysByStorageSourceId(2L)).thenReturn(List.of());
        when(fileObjectMapper.sumFileSizeByStorageSourceId(2L)).thenReturn(30L);

        Map<String, VirtualNode> activeTree = new HashMap<>(16);
        activeTree.put("0/report.pdf", buildNode(10L, 0L, VirtualNodeType.FILE, "report.pdf", "/report.pdf"));
        activeTree.put("0/.gitignore", buildNode(11L, 0L, VirtualNodeType.FILE, ".gitignore", "/.gitignore"));
        activeTree.put("0/clash", buildNode(12L, 0L, VirtualNodeType.FILE, "clash", "/clash"));

        when(virtualNodeMapper.selectActiveByParentIdAndName(anyLong(), anyString()))
            .thenAnswer(inv -> activeTree.get(inv.getArgument(0) + "/" + inv.getArgument(1)));
        when(virtualNodeMapper.selectActiveNamesByParentId(anyLong()))
            .thenAnswer(inv -> {
                String prefix = inv.getArgument(0) + "/";
                return activeTree.entrySet().stream()
                    .filter(e -> e.getKey().startsWith(prefix))
                    .map(e -> e.getValue().getName())
                    .toList();
            });
        when(virtualNodeMapper.selectById(anyLong())).thenAnswer(inv -> {
            Long id = inv.getArgument(0);
            return activeTree.values().stream().filter(n -> id.equals(n.getId())).findFirst().orElse(null);
        });
        AtomicLong seq = new AtomicLong(100L);
        doAnswer(inv -> {
            FileObject fo = inv.getArgument(0);
            fo.setId(seq.incrementAndGet());
            return 1;
        }).when(fileObjectMapper).insert(any(FileObject.class));
        doAnswer(inv -> {
            VirtualNode node = inv.getArgument(0);
            node.setId(seq.incrementAndGet());
            activeTree.put(node.getParentId() + "/" + node.getName(), node);
            return 1;
        }).when(virtualNodeMapper).insert(any(VirtualNode.class));

        when(storageAdapter.listObjects(config, "")).thenReturn(List.of(
            new RemoteEntry("report.pdf", 10L, null, "application/pdf", null),
            new RemoteEntry(".gitignore", 10L, null, "text/plain", null),
            new RemoteEntry("clash/child.txt", 10L, null, "text/plain", null),
            new RemoteEntry("clash/sibling.txt", 10L, null, "text/plain", null)
        ));

        StorageScanResponse renameResp = service.scanSource(2L, new StorageScanRequest(null, 0L, ConflictStrategy.AUTO_RENAME));
        assertThat(renameResp.importedFiles()).isEqualTo(4);
        assertThat(renameResp.createdDirectories()).isEqualTo(1);
        assertThat(activeTree).containsKey("0/report (1).pdf");
        assertThat(activeTree).containsKey("0/.gitignore (1)");
        assertThat(activeTree).containsKey("0/clash (1)");
        VirtualNode renamedDir = activeTree.get("0/clash (1)");
        assertThat(activeTree).containsKey(renamedDir.getId() + "/child.txt");
        assertThat(activeTree).containsKey(renamedDir.getId() + "/sibling.txt");

        when(storageAdapter.listObjects(config, "")).thenReturn(List.of(
            new RemoteEntry("skip-copy/report.pdf", 10L, null, "application/pdf", null)
        ));
        StorageScanResponse skipResp = service.scanSource(2L, new StorageScanRequest(null, 0L, ConflictStrategy.SKIP));
        assertThat(skipResp.importedFiles()).isEqualTo(1);
        assertThat(skipResp.skippedConflict()).isZero();

        when(storageAdapter.listObjects(config, "")).thenReturn(List.of(
            new RemoteEntry("report.pdf", 10L, null, "application/pdf", null)
        ));
        StorageScanResponse realSkip = service.scanSource(2L, new StorageScanRequest(null, 0L, ConflictStrategy.SKIP));
        assertThat(realSkip.importedFiles()).isZero();
        assertThat(realSkip.skippedConflict()).isEqualTo(1);
        assertThat(realSkip.warnings()).hasSize(1);
    }

    /**
     * 验证单条空条目、路径穿越与超长对象键被安全跳过且不中断同批合法文件
     */
    @Test
    void shouldSkipInvalidAndOversizedEntriesWithoutAbortingBatch() {
        StorageSource source = buildSource(3L, StorageType.LOCAL, HealthStatus.ONLINE, CIPHER_V1, 50L, Instant.now());
        StorageConfig config = buildConfig(3L, StorageType.LOCAL);
        stubSourceReady(source, config);
        when(fileObjectMapper.selectObjectKeysByStorageSourceId(3L)).thenReturn(List.of());
        String oversizedKey = "a".repeat(200) + "/" + "b".repeat(900) + ".txt";
        List<RemoteEntry> entries = new java.util.ArrayList<>(4);
        entries.add(null);
        entries.add(new RemoteEntry("../escape.txt", 10L, null, "text/plain", null));
        entries.add(new RemoteEntry(oversizedKey, 10L, null, "text/plain", null));
        entries.add(new RemoteEntry("valid.txt", 25L, null, "text/plain", null));
        when(storageAdapter.listObjects(config, "")).thenReturn(entries);
        stubAutoIncrementIds();

        StorageScanResponse resp = service.scanSource(3L, null);
        assertThat(resp.scannedTotal()).isEqualTo(4);
        assertThat(resp.importedFiles()).isEqualTo(1);
        assertThat(resp.failedCount()).isEqualTo(3);
        assertThat(resp.warnings()).hasSize(3);
    }

    /**
     * 验证非法 ID、缺失源、停用源、非法目标父目录以及同源并发扫描重入拦截
     */
    @Test
    void shouldRejectInvalidIdsDisabledSourceInvalidTargetParentAndConcurrentReentry() throws Exception {
        assertErrorCode(() -> service.scanSource(0L, null), ErrorCode.BAD_REQUEST);

        when(storageSourceMapper.selectById(404L)).thenReturn(null);
        assertErrorCode(() -> service.scanSource(404L, null), ErrorCode.NOT_FOUND);

        StorageSource disabled = buildSource(4L, StorageType.LOCAL, HealthStatus.DISABLED, CIPHER_V1, 0L, null);
        when(storageSourceMapper.selectById(4L)).thenReturn(disabled);
        assertErrorCode(() -> service.scanSource(4L, null), ErrorCode.CONFLICT);

        StorageSource active = buildSource(5L, StorageType.LOCAL, HealthStatus.ONLINE, CIPHER_V1, 0L, null);
        when(storageSourceMapper.selectById(5L)).thenReturn(active);
        when(virtualNodeMapper.selectById(99L)).thenReturn(null);
        assertErrorCode(() -> service.scanSource(5L, new StorageScanRequest(null, 99L, null)), ErrorCode.NOT_FOUND);

        VirtualNode fileNode = buildNode(98L, 0L, VirtualNodeType.FILE, "a.txt", "/a.txt");
        when(virtualNodeMapper.selectById(98L)).thenReturn(fileNode);
        assertErrorCode(() -> service.scanSource(5L, new StorageScanRequest(null, 98L, null)), ErrorCode.BAD_REQUEST);

        StorageSource concurrentSource = buildSource(6L, StorageType.S3, HealthStatus.ONLINE, CIPHER_V1, 0L, null);
        StorageConfig concurrentConfig = buildConfig(6L, StorageType.S3);
        stubSourceReady(concurrentSource, concurrentConfig);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        when(storageAdapter.listObjects(concurrentConfig, "")).thenAnswer(inv -> {
            entered.countDown();
            release.await(5, TimeUnit.SECONDS);
            return List.of();
        });

        ExecutorService pool = new ThreadPoolExecutor(
            1, 1, 0L, TimeUnit.MILLISECONDS,
            new LinkedBlockingQueue<>(1),
            r -> new Thread(r, "scan-reentry-test")
        );
        try {
            Future<StorageScanResponse> first = pool.submit(() -> service.scanSource(6L, null));
            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
            assertErrorCode(() -> service.scanSource(6L, null), ErrorCode.CONFLICT);
            release.countDown();
            assertThat(first.get(5, TimeUnit.SECONDS).importedFiles()).isZero();
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
    }

    /**
     * 验证扫描中途存储源配置变更时中止入库，并发唯一键冲突且对象已存在时幂等跳过
     */
    @Test
    void shouldAbortWhenSourceChangedMidScanAndHandleConcurrentUniqueViolation() {
        StorageSource before = buildSource(7L, StorageType.S3, HealthStatus.ONLINE, CIPHER_V1, 0L, null);
        StorageSource changed = buildSource(7L, StorageType.S3, HealthStatus.ONLINE, CIPHER_V2, 0L, null);
        StorageConfig config = buildConfig(7L, StorageType.S3);
        when(storageSourceMapper.selectById(7L)).thenReturn(before);
        when(storageSourceMapper.selectByIdForUpdate(7L)).thenReturn(changed);
        when(storageConfigCodec.decryptConfig(7L, StorageType.S3, "/", CIPHER_V1)).thenReturn(config);
        when(storageAdapterFactory.getAdapter(StorageType.S3)).thenReturn(storageAdapter);
        when(storageAdapter.listObjects(config, "")).thenReturn(List.of(
            new RemoteEntry("a.txt", 10L, null, "text/plain", null)
        ));
        when(fileObjectMapper.selectObjectKeysByStorageSourceId(7L)).thenReturn(List.of());
        assertErrorCode(() -> service.scanSource(7L, null), ErrorCode.CONFLICT);
        verify(fileObjectMapper, never()).insert(any(FileObject.class));

        when(storageSourceMapper.selectByIdForUpdate(7L)).thenReturn(before);
        doAnswer(inv -> {
            throw new DuplicateKeyException("dup key");
        }).when(fileObjectMapper).insert(any(FileObject.class));
        when(fileObjectMapper.selectCount(any())).thenReturn(1L);

        StorageScanResponse resp = service.scanSource(7L, null);
        assertThat(resp.importedFiles()).isZero();
        assertThat(resp.skippedExisting()).isEqualTo(1);
        assertThat(resp.failedCount()).isZero();
    }

    /**
     * 验证 LOCAL 源不覆写已用容量，WEBDAV 已探活且服务端已用容量更大时不缩减
     */
    @Test
    void shouldNotOverwriteLocalUsedBytesAndRespectWebDavQuota() {
        StorageSource local = buildSource(8L, StorageType.LOCAL, HealthStatus.ONLINE, CIPHER_V1, 99999L, Instant.now());
        StorageConfig localConfig = buildConfig(8L, StorageType.LOCAL);
        stubSourceReady(local, localConfig);
        when(fileObjectMapper.selectObjectKeysByStorageSourceId(8L)).thenReturn(List.of());
        when(storageAdapter.listObjects(localConfig, "")).thenReturn(List.of(
            new RemoteEntry("local.txt", 100L, null, "text/plain", null)
        ));
        stubAutoIncrementIds();

        service.scanSource(8L, null);
        verify(storageSourceMapper, never()).update(isNull(), any());

        StorageSource webdav = buildSource(9L, StorageType.WEBDAV, HealthStatus.ONLINE, CIPHER_V1, 50000L, Instant.now());
        StorageConfig davConfig = buildConfig(9L, StorageType.WEBDAV);
        stubSourceReady(webdav, davConfig);
        when(fileObjectMapper.selectObjectKeysByStorageSourceId(9L)).thenReturn(List.of());
        when(fileObjectMapper.sumFileSizeByStorageSourceId(9L)).thenReturn(100L);
        when(storageAdapter.listObjects(davConfig, "")).thenReturn(List.of(
            new RemoteEntry("dav.txt", 100L, null, "text/plain", null)
        ));

        service.scanSource(9L, null);
        verify(storageSourceMapper, never()).update(isNull(), any());
        verify(fileObjectMapper, times(2)).insert(any(FileObject.class));
        verify(virtualNodeMapper, times(2)).insert(any(VirtualNode.class));
        verify(storageSourceMapper, times(2)).selectByIdForUpdate(eq(9L));
    }

    private void stubSourceReady(StorageSource source, StorageConfig config) {
        when(storageSourceMapper.selectById(source.getId())).thenReturn(source);
        lenient().when(storageSourceMapper.selectByIdForUpdate(source.getId())).thenReturn(source);
        when(storageConfigCodec.decryptConfig(source.getId(), source.getSourceType(), "/", source.getEncryptedConfig()))
            .thenReturn(config);
        when(storageAdapterFactory.getAdapter(source.getSourceType())).thenReturn(storageAdapter);
    }

    private void stubAutoIncrementIds() {
        AtomicLong seq = new AtomicLong(10L);
        doAnswer(inv -> {
            FileObject fo = inv.getArgument(0);
            fo.setId(seq.incrementAndGet());
            return 1;
        }).when(fileObjectMapper).insert(any(FileObject.class));
        doAnswer(inv -> {
            VirtualNode node = inv.getArgument(0);
            node.setId(seq.incrementAndGet());
            return 1;
        }).when(virtualNodeMapper).insert(any(VirtualNode.class));
    }

    private void assertErrorCode(org.assertj.core.api.ThrowableAssert.ThrowingCallable call, ErrorCode expected) {
        assertThatThrownBy(call)
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(expected);
    }

    private StorageSource buildSource(
        Long id,
        StorageType type,
        HealthStatus status,
        String cipher,
        long usedBytes,
        Instant lastProbedAt
    ) {
        StorageSource source = new StorageSource();
        source.setId(id);
        source.setName("src-" + id);
        source.setSourceType(type);
        source.setBasePath("/");
        source.setEncryptedConfig(cipher);
        source.setTotalBytes(100_000L);
        source.setUsedBytes(usedBytes);
        source.setPriorityWeight(50);
        source.setHealthStatus(status);
        source.setLastProbedAt(lastProbedAt);
        return source;
    }

    private StorageConfig buildConfig(Long sourceId, StorageType type) {
        return StorageConfig.builder()
            .sourceId(sourceId)
            .sourceType(type)
            .basePath("/")
            .build();
    }

    private VirtualNode buildNode(Long id, long parentId, VirtualNodeType type, String name, String path) {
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
