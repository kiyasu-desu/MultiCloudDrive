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
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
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
     * 记录每次编程式事务回调的事务状态，用于断言回滚标记
     */
    private List<SimpleTransactionStatus> recordedStatuses;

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
        recordedStatuses = new ArrayList<>();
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
            SimpleTransactionStatus status = new SimpleTransactionStatus();
            recordedStatuses.add(status);
            return callback.doInTransaction(status);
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
        when(fileObjectMapper.selectExistingObjectKeys(eq(1L), any())).thenReturn(List.of("docs/2026/existing.txt"));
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
     * 验证 AUTO_RENAME（含点文件与目录/文件碰撞）与 SKIP 冲突策略及回滚标记
     */
    @Test
    void shouldHandleAutoRenameAndSkipConflictStrategiesIncludingDotfileAndDirFileCollision() {
        StorageSource source = buildSource(2L, StorageType.S3, HealthStatus.ONLINE, CIPHER_V1, 0L, null);
        StorageConfig config = buildConfig(2L, StorageType.S3);
        stubSourceReady(source, config);
        when(fileObjectMapper.selectExistingObjectKeys(eq(2L), any())).thenReturn(List.of());
        when(fileObjectMapper.sumFileSizeByStorageSourceId(2L)).thenReturn(30L);

        Map<String, VirtualNode> activeTree = new HashMap<>(16);
        activeTree.put("0/report.pdf", buildNode(10L, 0L, VirtualNodeType.FILE, "report.pdf", "/report.pdf"));
        activeTree.put("0/.gitignore", buildNode(11L, 0L, VirtualNodeType.FILE, ".gitignore", "/.gitignore"));
        activeTree.put("0/clash", buildNode(12L, 0L, VirtualNodeType.FILE, "clash", "/clash"));
        stubTreeMapper(activeTree);
        stubAutoIncrementIdsIntoTree(activeTree);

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

        recordedStatuses.clear();
        when(storageAdapter.listObjects(config, "")).thenReturn(List.of(
            new RemoteEntry("report.pdf", 10L, null, "application/pdf", null)
        ));
        StorageScanResponse realSkip = service.scanSource(2L, new StorageScanRequest(null, 0L, ConflictStrategy.SKIP));
        assertThat(realSkip.importedFiles()).isZero();
        assertThat(realSkip.skippedConflict()).isEqualTo(1);
        assertThat(realSkip.warnings()).hasSize(1);
        assertThat(recordedStatuses).hasSize(1);
        assertThat(recordedStatuses.get(0).isRollbackOnly()).isTrue();
    }

    /**
     * 验证 SKIP 与 AUTO_RENAME 在并发 23505 冲突时均会有限次重试，并在耗尽后按策略区分记账
     */
    @Test
    void shouldRetryUniqueViolationForSkipAndAutoRenameAndCountExhaustedAutoRenameAsFailure() {
        StorageSource source = buildSource(10L, StorageType.S3, HealthStatus.ONLINE, CIPHER_V1, 0L, null);
        StorageConfig config = buildConfig(10L, StorageType.S3);
        stubSourceReady(source, config);
        when(fileObjectMapper.selectExistingObjectKeys(eq(10L), any())).thenReturn(List.of());
        when(fileObjectMapper.selectCount(any())).thenReturn(0L);
        when(fileObjectMapper.sumFileSizeByStorageSourceId(10L)).thenReturn(20L);
        AtomicLong fileSeq = new AtomicLong(10L);
        doAnswer(inv -> {
            FileObject fo = inv.getArgument(0);
            fo.setId(fileSeq.incrementAndGet());
            return 1;
        }).when(fileObjectMapper).insert(any(FileObject.class));

        // 1) SKIP 并发建目录 23505：首次失败，重试成功
        AtomicInteger skipDirAttempts = new AtomicInteger(0);
        when(storageAdapter.listObjects(config, "")).thenReturn(List.of(
            new RemoteEntry("shared/b.txt", 10L, null, "text/plain", null)
        ));
        doAnswer(inv -> {
            VirtualNode node = inv.getArgument(0);
            if (node.getNodeType() == VirtualNodeType.DIR && skipDirAttempts.incrementAndGet() == 1) {
                throw new DuplicateKeyException("dup dir");
            }
            node.setId(100L + skipDirAttempts.get());
            return 1;
        }).when(virtualNodeMapper).insert(any(VirtualNode.class));

        StorageScanResponse skipRetryOk = service.scanSource(10L, new StorageScanRequest(null, 0L, ConflictStrategy.SKIP));
        assertThat(skipRetryOk.importedFiles()).isEqualTo(1);
        assertThat(skipRetryOk.skippedConflict()).isZero();
        assertThat(skipRetryOk.failedCount()).isZero();

        // 2) AUTO_RENAME 并发 23505：首次失败，重试成功
        AtomicInteger renameAttempts = new AtomicInteger(0);
        doAnswer(inv -> {
            VirtualNode node = inv.getArgument(0);
            if (node.getNodeType() == VirtualNodeType.DIR && renameAttempts.incrementAndGet() == 1) {
                throw new DuplicateKeyException("dup dir");
            }
            node.setId(200L + renameAttempts.get());
            return 1;
        }).when(virtualNodeMapper).insert(any(VirtualNode.class));

        StorageScanResponse renameRetryOk = service.scanSource(10L, new StorageScanRequest(null, 0L, ConflictStrategy.AUTO_RENAME));
        assertThat(renameRetryOk.importedFiles()).isEqualTo(1);
        assertThat(renameRetryOk.failedCount()).isZero();

        // 3) AUTO_RENAME 连续 23505 重试耗尽 -> failedCount++
        doAnswer(inv -> {
            throw new DuplicateKeyException("persistent dup");
        }).when(virtualNodeMapper).insert(any(VirtualNode.class));

        StorageScanResponse renameExhausted = service.scanSource(10L, new StorageScanRequest(null, 0L, ConflictStrategy.AUTO_RENAME));
        assertThat(renameExhausted.importedFiles()).isZero();
        assertThat(renameExhausted.skippedConflict()).isZero();
        assertThat(renameExhausted.failedCount()).isEqualTo(1);
        assertThat(renameExhausted.warnings().get(0)).contains("重试耗尽");

        // 4) SKIP 连续 23505 重试耗尽 -> skippedConflict++
        StorageScanResponse skipExhausted = service.scanSource(10L, new StorageScanRequest(null, 0L, ConflictStrategy.SKIP));
        assertThat(skipExhausted.importedFiles()).isZero();
        assertThat(skipExhausted.skippedConflict()).isEqualTo(1);
        assertThat(skipExhausted.failedCount()).isZero();
    }

    /**
     * 验证 prefix 子目录边界过滤与超长 prefix 入口拦截
     */
    @Test
    void shouldFilterPrefixByDirectoryBoundaryAndRejectOversizedPrefix() {
        assertErrorCode(
            () -> service.scanSource(11L, new StorageScanRequest("a".repeat(513), 0L, null)),
            ErrorCode.BAD_REQUEST
        );

        StorageSource source = buildSource(11L, StorageType.S3, HealthStatus.ONLINE, CIPHER_V1, 0L, null);
        StorageConfig config = buildConfig(11L, StorageType.S3);
        stubSourceReady(source, config);
        when(fileObjectMapper.selectExistingObjectKeys(eq(11L), any())).thenReturn(List.of());
        when(fileObjectMapper.sumFileSizeByStorageSourceId(11L)).thenReturn(30L);
        stubAutoIncrementIds();

        when(storageAdapter.listObjects(config, "docs")).thenReturn(List.of(
            new RemoteEntry("docs/a.txt", 10L, null, "text/plain", null),
            new RemoteEntry("docs", 10L, null, "text/plain", null),
            new RemoteEntry("docs-archive/b.txt", 10L, null, "text/plain", null),
            new RemoteEntry("docs.txt", 10L, null, "text/plain", null)
        ));

        StorageScanResponse noSlashResp = service.scanSource(11L, new StorageScanRequest("docs", 0L, null));
        assertThat(noSlashResp.scannedTotal()).isEqualTo(2);
        assertThat(noSlashResp.importedFiles()).isEqualTo(2);

        StorageScanResponse dirSlashResp = service.scanSource(11L, new StorageScanRequest("docs/", 0L, null));
        assertThat(dirSlashResp.scannedTotal()).isEqualTo(1);
        assertThat(dirSlashResp.importedFiles()).isEqualTo(1);
    }

    /**
     * 验证已有对象键按 500 条分批查询且同批次重复键只导入一次
     */
    @Test
    @SuppressWarnings("unchecked")
    void shouldQueryExistingObjectKeysInBoundedBatchesAndDeduplicateWithinBatch() {
        StorageSource source = buildSource(12L, StorageType.LOCAL, HealthStatus.ONLINE, CIPHER_V1, 0L, Instant.now());
        StorageConfig config = buildConfig(12L, StorageType.LOCAL);
        stubSourceReady(source, config);
        when(fileObjectMapper.selectExistingObjectKeys(eq(12L), any())).thenReturn(List.of());
        stubAutoIncrementIds();

        List<RemoteEntry> entries = new ArrayList<>(503);
        for (int i = 0; i < 500; i++) {
            entries.add(new RemoteEntry("file-" + i + ".txt", 1L, null, "text/plain", null));
        }
        entries.add(new RemoteEntry("file-500.txt", 1L, null, "text/plain", null));
        entries.add(new RemoteEntry("file-500.txt", 1L, null, "text/plain", null));
        entries.add(new RemoteEntry("file-501.txt", 1L, null, "text/plain", null));
        when(storageAdapter.listObjects(config, "")).thenReturn(entries);

        StorageScanResponse resp = service.scanSource(12L, null);
        assertThat(resp.scannedTotal()).isEqualTo(503);
        assertThat(resp.importedFiles()).isEqualTo(502);
        assertThat(resp.skippedExisting()).isEqualTo(1);

        ArgumentCaptor<Collection<String>> batchCaptor = ArgumentCaptor.forClass(Collection.class);
        verify(fileObjectMapper, times(2)).selectExistingObjectKeys(eq(12L), batchCaptor.capture());
        assertThat(batchCaptor.getAllValues().get(0)).hasSize(500);
        assertThat(batchCaptor.getAllValues().get(1)).hasSize(2);
    }

    /**
     * 验证事务内读取目标父目录实时共享锁路径，且重映射目录父节点变化后不再错误复用
     */
    @Test
    void shouldUseLiveLockedTargetParentPathAndInvalidateMovedRemappedDirCache() {
        StorageSource source = buildSource(13L, StorageType.LOCAL, HealthStatus.ONLINE, CIPHER_V1, 0L, Instant.now());
        StorageConfig config = buildConfig(13L, StorageType.LOCAL);
        stubSourceReady(source, config);
        when(fileObjectMapper.selectExistingObjectKeys(eq(13L), any())).thenReturn(List.of());

        VirtualNode beforeRename = buildNode(50L, 0L, VirtualNodeType.DIR, "inbox", "/inbox");
        VirtualNode afterRename = buildNode(50L, 0L, VirtualNodeType.DIR, "archive", "/archive");
        Map<String, VirtualNode> activeTree = new HashMap<>(16);
        activeTree.put("50/clash", buildNode(51L, 50L, VirtualNodeType.FILE, "clash", "/archive/clash"));
        stubTreeMapper(activeTree);

        when(virtualNodeMapper.selectById(50L)).thenReturn(beforeRename);
        when(virtualNodeMapper.selectByIdForShare(50L)).thenReturn(afterRename);

        AtomicLong seq = new AtomicLong(200L);
        doAnswer(inv -> {
            FileObject fo = inv.getArgument(0);
            fo.setId(seq.incrementAndGet());
            return 1;
        }).when(fileObjectMapper).insert(any(FileObject.class));
        doAnswer(inv -> {
            VirtualNode node = inv.getArgument(0);
            node.setId(seq.incrementAndGet());
            activeTree.put(node.getParentId() + "/" + node.getName(), node);
            // 模拟首个重映射目录创建后在下一条文件处理前被移动至其他父目录
            if (node.getNodeType() == VirtualNodeType.DIR && "clash (1)".equals(node.getName())) {
                node.setParentId(999L);
            }
            return 1;
        }).when(virtualNodeMapper).insert(any(VirtualNode.class));

        when(storageAdapter.listObjects(config, "")).thenReturn(List.of(
            new RemoteEntry("file.txt", 10L, null, "text/plain", null),
            new RemoteEntry("clash/a.txt", 10L, null, "text/plain", null),
            new RemoteEntry("clash/b.txt", 10L, null, "text/plain", null)
        ));

        StorageScanResponse resp = service.scanSource(13L, new StorageScanRequest(null, 50L, ConflictStrategy.AUTO_RENAME));
        assertThat(resp.importedFiles()).isEqualTo(3);
        assertThat(resp.createdDirectories()).isEqualTo(2);
        assertThat(activeTree.get("50/file.txt").getLogicalPath()).isEqualTo("/archive/file.txt");
    }

    /**
     * 验证单条空条目、路径穿越与超长对象键被安全跳过且不中断同批合法文件
     */
    @Test
    void shouldSkipInvalidAndOversizedEntriesWithoutAbortingBatch() {
        StorageSource source = buildSource(3L, StorageType.LOCAL, HealthStatus.ONLINE, CIPHER_V1, 50L, Instant.now());
        StorageConfig config = buildConfig(3L, StorageType.LOCAL);
        stubSourceReady(source, config);
        when(fileObjectMapper.selectExistingObjectKeys(eq(3L), any())).thenReturn(List.of());
        String oversizedKey = "a".repeat(200) + "/" + "b".repeat(900) + ".txt";
        List<RemoteEntry> entries = new ArrayList<>(4);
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
     * 验证 MIME 规范化、超长伪扩展名回退、告警上限截断、超长段与非唯一键异常及快照脱敏
     */
    @Test
    void shouldNormalizeMimeHandleLongPseudoExtensionEnforceLimitsAndMaskSnapshot() {
        StorageScanServiceImpl.ScanSnapshot snapshot = new StorageScanServiceImpl.ScanSnapshot(
            14L, StorageType.S3, CIPHER_V1, "/"
        );
        assertThat(snapshot.toString()).doesNotContain(CIPHER_V1).contains("***");

        StorageSource source = buildSource(14L, StorageType.LOCAL, HealthStatus.ONLINE, CIPHER_V1, 0L, Instant.now());
        StorageConfig config = buildConfig(14L, StorageType.LOCAL);
        stubSourceReady(source, config);
        when(fileObjectMapper.selectExistingObjectKeys(eq(14L), any())).thenReturn(List.of());

        String pseudoExtName = "1." + "a".repeat(250);
        Map<String, VirtualNode> activeTree = new HashMap<>(16);
        activeTree.put("0/" + pseudoExtName, buildNode(60L, 0L, VirtualNodeType.FILE, pseudoExtName, "/" + pseudoExtName));
        stubTreeMapper(activeTree);
        stubAutoIncrementIdsIntoTree(activeTree);

        when(storageAdapter.listObjects(config, "")).thenReturn(List.of(
            new RemoteEntry("doc.md", 10L, null, "application/octet-stream; charset=binary", null),
            new RemoteEntry("raw.bin", 10L, null, "Text/Plain; charset=utf-8", null),
            new RemoteEntry(pseudoExtName, 10L, null, "text/plain", null)
        ));

        StorageScanResponse resp = service.scanSource(14L, new StorageScanRequest(null, 0L, ConflictStrategy.AUTO_RENAME));
        assertThat(resp.importedFiles()).isEqualTo(3);

        ArgumentCaptor<FileObject> fileCaptor = ArgumentCaptor.forClass(FileObject.class);
        verify(fileObjectMapper, times(3)).insert(fileCaptor.capture());
        List<FileObject> inserted = fileCaptor.getAllValues();
        assertThat(inserted.get(0).getMimeType()).isEqualTo("text/markdown");
        assertThat(inserted.get(1).getMimeType()).isEqualTo("text/plain");
        assertThat(activeTree.values().stream()
            .filter(n -> n.getName().endsWith(" (1)"))
            .findFirst()).isPresent()
            .get()
            .satisfies(n -> assertThat(n.getName().length()).isLessThanOrEqualTo(255));

        // 测试告警上限截断、超长段与非唯一键约束异常
        List<RemoteEntry> invalidEntries = new ArrayList<>(56);
        invalidEntries.add(new RemoteEntry("s".repeat(260) + ".txt", 1L, null, "text/plain", null));
        for (int i = 0; i < 53; i++) {
            invalidEntries.add(null);
        }
        invalidEntries.add(new RemoteEntry("check-fail.txt", 1L, null, "text/plain", null));
        when(storageAdapter.listObjects(config, "")).thenReturn(invalidEntries);
        doAnswer(inv -> {
            throw new DataIntegrityViolationException("check failed", new SQLException("chk", "23514"));
        }).when(fileObjectMapper).insert(any(FileObject.class));

        StorageScanResponse limitResp = service.scanSource(14L, null);
        assertThat(limitResp.failedCount()).isEqualTo(55);
        assertThat(limitResp.warnings()).hasSize(50);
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
     * 验证扫描中途存储源配置变更中止入库、已导入文件在中止时仍刷新容量，以及并发唯一键已存在时幂等跳过
     */
    @Test
    void shouldAbortWhenSourceChangedMidScanRefreshUsedBytesAndHandleConcurrentUniqueViolation() {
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
        when(fileObjectMapper.selectExistingObjectKeys(eq(7L), any())).thenReturn(List.of());
        assertErrorCode(() -> service.scanSource(7L, null), ErrorCode.CONFLICT);
        verify(fileObjectMapper, never()).insert(any(FileObject.class));

        // 第 1 条成功、第 2 条触发源停用中止时，finally 仍刷新已用容量
        StorageSource disabledMidScan = buildSource(7L, StorageType.S3, HealthStatus.DISABLED, CIPHER_V1, 0L, null);
        when(storageAdapter.listObjects(config, "")).thenReturn(List.of(
            new RemoteEntry("first.txt", 50L, null, "text/plain", null),
            new RemoteEntry("second.txt", 60L, null, "text/plain", null)
        ));
        when(storageSourceMapper.selectByIdForUpdate(7L))
            .thenReturn(before)
            .thenReturn(disabledMidScan)
            .thenReturn(before);
        when(fileObjectMapper.sumFileSizeByStorageSourceId(7L)).thenReturn(50L);
        stubAutoIncrementIds();
        assertErrorCode(() -> service.scanSource(7L, null), ErrorCode.CONFLICT);
        verify(storageSourceMapper).update(isNull(), any());

        // 并发唯一键冲突且对象已存在时幂等跳过
        when(storageAdapter.listObjects(config, "")).thenReturn(List.of(
            new RemoteEntry("a.txt", 10L, null, "text/plain", null)
        ));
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
     * 验证 LOCAL 保护、0 字节无变化跳过刷新以及 WEBDAV 正向/保守容量回写策略
     */
    @Test
    void shouldRespectLocalZeroChangeSkipAndWebDavRefreshStrategies() {
        StorageSource local = buildSource(8L, StorageType.LOCAL, HealthStatus.ONLINE, CIPHER_V1, 99999L, Instant.now());
        StorageConfig localConfig = buildConfig(8L, StorageType.LOCAL);
        stubSourceReady(local, localConfig);
        when(fileObjectMapper.selectExistingObjectKeys(eq(8L), any())).thenReturn(List.of());
        when(storageAdapter.listObjects(localConfig, "")).thenReturn(List.of(
            new RemoteEntry("local.txt", 100L, null, "text/plain", null)
        ));
        stubAutoIncrementIds();
        service.scanSource(8L, null);
        verify(storageSourceMapper, never()).update(isNull(), any());

        // S3 无字节变化（如导入 0 字节文件）跳过冗余 UPDATE
        StorageSource s3Noop = buildSource(15L, StorageType.S3, HealthStatus.ONLINE, CIPHER_V1, 100L, Instant.now());
        StorageConfig s3Config = buildConfig(15L, StorageType.S3);
        stubSourceReady(s3Noop, s3Config);
        when(fileObjectMapper.selectExistingObjectKeys(eq(15L), any())).thenReturn(List.of());
        when(fileObjectMapper.sumFileSizeByStorageSourceId(15L)).thenReturn(100L);
        when(storageAdapter.listObjects(s3Config, "")).thenReturn(List.of(
            new RemoteEntry("empty.txt", 0L, null, "text/plain", null)
        ));
        service.scanSource(15L, null);
        verify(storageSourceMapper, never()).update(isNull(), any());

        // WebDAV 已探活且服务端已用更大时不缩减
        StorageSource webdavLarger = buildSource(9L, StorageType.WEBDAV, HealthStatus.ONLINE, CIPHER_V1, 50000L, Instant.now());
        StorageConfig davConfig = buildConfig(9L, StorageType.WEBDAV);
        stubSourceReady(webdavLarger, davConfig);
        when(fileObjectMapper.selectExistingObjectKeys(eq(9L), any())).thenReturn(List.of());
        when(fileObjectMapper.sumFileSizeByStorageSourceId(9L)).thenReturn(100L);
        when(storageAdapter.listObjects(davConfig, "")).thenReturn(List.of(
            new RemoteEntry("dav.txt", 100L, null, "text/plain", null)
        ));
        service.scanSource(9L, null);
        verify(storageSourceMapper, never()).update(isNull(), any());

        // WebDAV 未探活（lastProbedAt == null）时正向回写已纳管总字节
        StorageSource webdavUnprobed = buildSource(16L, StorageType.WEBDAV, HealthStatus.UNVERIFIED, CIPHER_V1, 0L, null);
        StorageConfig davUnprobedCfg = buildConfig(16L, StorageType.WEBDAV);
        stubSourceReady(webdavUnprobed, davUnprobedCfg);
        when(fileObjectMapper.selectExistingObjectKeys(eq(16L), any())).thenReturn(List.of());
        when(fileObjectMapper.sumFileSizeByStorageSourceId(16L)).thenReturn(200L);
        when(storageAdapter.listObjects(davUnprobedCfg, "")).thenReturn(List.of(
            new RemoteEntry("dav-new.txt", 200L, null, "text/plain", null)
        ));
        service.scanSource(16L, null);

        // WebDAV 已探活但当前已用小于已纳管总字节时正向补齐
        StorageSource webdavBehind = buildSource(17L, StorageType.WEBDAV, HealthStatus.ONLINE, CIPHER_V1, 50L, Instant.now());
        StorageConfig davBehindCfg = buildConfig(17L, StorageType.WEBDAV);
        stubSourceReady(webdavBehind, davBehindCfg);
        when(fileObjectMapper.selectExistingObjectKeys(eq(17L), any())).thenReturn(List.of());
        when(fileObjectMapper.sumFileSizeByStorageSourceId(17L)).thenReturn(300L);
        when(storageAdapter.listObjects(davBehindCfg, "")).thenReturn(List.of(
            new RemoteEntry("dav-grow.txt", 250L, null, "text/plain", null)
        ));
        service.scanSource(17L, null);
        verify(storageSourceMapper, times(2)).update(isNull(), any());
    }

    private void stubTreeMapper(Map<String, VirtualNode> activeTree) {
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
        lenient().when(virtualNodeMapper.selectById(anyLong())).thenAnswer(inv -> {
            Long id = inv.getArgument(0);
            return activeTree.values().stream().filter(n -> id.equals(n.getId())).findFirst().orElse(null);
        });
    }

    private void stubAutoIncrementIdsIntoTree(Map<String, VirtualNode> activeTree) {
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
