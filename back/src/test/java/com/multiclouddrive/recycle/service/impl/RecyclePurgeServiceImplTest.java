package com.multiclouddrive.recycle.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.multiclouddrive.common.api.ErrorCode;
import com.multiclouddrive.common.exception.BusinessException;
import com.multiclouddrive.recycle.dto.RecyclePurgeRequest;
import com.multiclouddrive.recycle.dto.RecyclePurgeResponse;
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
import com.multiclouddrive.vfs.mapper.FileObjectMapper;
import com.multiclouddrive.vfs.mapper.VirtualNodeMapper;
import com.multiclouddrive.vfs.model.VirtualNodeStatus;
import com.multiclouddrive.vfs.model.VirtualNodeType;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.function.Consumer;
import java.util.stream.LongStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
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
 * {@link RecyclePurgeServiceImpl} 三阶段物理销毁单元测试
 */
@ExtendWith(MockitoExtension.class)
class RecyclePurgeServiceImplTest {

    /**
     * 测试密文占位符
     */
    private static final String ENC_PLACEHOLDER = "enc-placeholder";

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
     * 存储配置编解码器模拟对象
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
     * 被测彻底物理销毁服务
     */
    private RecyclePurgeServiceImpl purgeService;

    /**
     * 初始化被测服务与编程式事务透传行为
     */
    @BeforeEach
    void setUp() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), StorageSource.class);
        purgeService = new RecyclePurgeServiceImpl(
            virtualNodeMapper, fileObjectMapper, storageSourceMapper,
            storageConfigCodec, storageAdapterFactory, transactionTemplate
        );
        lenient().when(transactionTemplate.execute(any())).thenAnswer(invocation -> {
            TransactionCallback<?> callback = invocation.getArgument(0);
            return callback.doInTransaction(mock(TransactionStatus.class));
        });
        lenient().doAnswer(invocation -> {
            Consumer<TransactionStatus> action = invocation.getArgument(0);
            action.accept(mock(TransactionStatus.class));
            return null;
        }).when(transactionTemplate).executeWithoutResult(any());
    }

    /**
     * 验证三阶段销毁严格遵守全局锁序，归零对象删盘并回退容量，共享对象仅扣减引用计数（允许位于离线源）
     */
    @Test
    void shouldExecuteThreePhasePurgeInGlobalLockOrderAndProtectSharedRefCount() {
        VirtualNode dir = node(1L, 0L, VirtualNodeType.DIR, "docs", null);
        VirtualNode solo = node(2L, 1L, VirtualNodeType.FILE, "solo.txt", 101L);
        VirtualNode shared = node(3L, 0L, VirtualNodeType.FILE, "shared.txt", 102L);
        FileObject foSolo = fileObject(101L, 10L, "k1", 40L, 1);
        FileObject foShared = fileObject(102L, 20L, "k2", 80L, 2);
        StorageSource online = source(10L, HealthStatus.ONLINE);
        StorageSource offline = source(20L, HealthStatus.OFFLINE);
        StorageConfig cfg = mock(StorageConfig.class);

        when(virtualNodeMapper.selectRecycledSubtreeFileObjectIds(List.of(1L, 3L))).thenReturn(List.of(101L, 102L));
        when(fileObjectMapper.selectStorageSourceIdsByFileObjectIds(List.of(101L, 102L))).thenReturn(List.of(10L, 20L));
        when(storageSourceMapper.selectByIdsForUpdate(List.of(10L, 20L))).thenReturn(List.of(online, offline));
        when(fileObjectMapper.selectByIdsForUpdate(List.of(101L, 102L))).thenReturn(List.of(foSolo, foShared));
        when(virtualNodeMapper.selectRecycledSubtreesForUpdate(List.of(1L, 3L), 0L)).thenReturn(List.of(dir, solo, shared));
        when(virtualNodeMapper.markPurged(any(), any())).thenReturn(1);
        when(fileObjectMapper.decrementRefCount(any(), anyInt(), any())).thenReturn(1);
        when(fileObjectMapper.countNonPurgedVirtualNodes(101L)).thenReturn(0L);
        when(storageConfigCodec.decryptConfig(10L, StorageType.LOCAL, "/tmp", ENC_PLACEHOLDER)).thenReturn(cfg);
        when(storageAdapterFactory.getAdapter(StorageType.LOCAL)).thenReturn(storageAdapter);
        when(storageSourceMapper.selectByIdsForUpdate(List.of(10L))).thenReturn(List.of(online));
        when(fileObjectMapper.selectByIdsForUpdate(List.of(101L))).thenReturn(List.of(foSolo));
        when(fileObjectMapper.deleteIfZeroRefCount(101L)).thenReturn(1);
        when(storageSourceMapper.decrementUsedBytes(eq(10L), eq(40L), any(Instant.class))).thenReturn(1);

        RecyclePurgeResponse resp = purgeService.purge(new RecyclePurgeRequest(List.of(1L, 3L, 1L)));

        assertThat(resp).isEqualTo(new RecyclePurgeResponse(3, 1, 40L, 0));
        InOrder order = inOrder(storageSourceMapper, fileObjectMapper, virtualNodeMapper, storageAdapter);
        order.verify(storageSourceMapper).selectByIdsForUpdate(List.of(10L, 20L));
        order.verify(fileObjectMapper).selectByIdsForUpdate(List.of(101L, 102L));
        order.verify(virtualNodeMapper).selectRecycledSubtreesForUpdate(List.of(1L, 3L), 0L);
        order.verify(storageAdapter).delete(cfg, "k1");
        order.verify(fileObjectMapper).deleteIfZeroRefCount(101L);
        order.verify(storageSourceMapper).decrementUsedBytes(eq(10L), eq(40L), any(Instant.class));
        verify(storageAdapter, never()).delete(any(), eq("k2"));
        verify(fileObjectMapper, never()).deleteIfZeroRefCount(102L);
    }

    /**
     * 验证阶段 2 遇 503 时触发 {@code ONLINE -> DEGRADED} 降级并暂留记录；非 503 异常仅延期不降级
     */
    @Test
    void shouldDegradeOnlineSourceOn503AndDeferPhysicalDeleteWithoutReclaimingBytes() {
        StorageConfig cfg = mock(StorageConfig.class);
        when(storageConfigCodec.decryptConfig(10L, StorageType.LOCAL, "/tmp", ENC_PLACEHOLDER)).thenReturn(cfg);
        when(storageAdapterFactory.getAdapter(StorageType.LOCAL)).thenReturn(storageAdapter);

        mockSingleZeroRefPurge(5L, 201L, 10L, "k503", 50L, HealthStatus.ONLINE);
        doThrow(new StorageException(ErrorCode.STORAGE_UNAVAILABLE, "timeout")).when(storageAdapter).delete(cfg, "k503");
        RecyclePurgeResponse res503 = purgeService.purge(new RecyclePurgeRequest(List.of(5L)));
        assertThat(res503).isEqualTo(new RecyclePurgeResponse(1, 0, 0L, 1));
        verify(storageSourceMapper).update(isNull(), any());
        verify(fileObjectMapper, never()).deleteIfZeroRefCount(201L);
        verify(storageSourceMapper, never()).decrementUsedBytes(any(), any(Long.class), any());

        mockSingleZeroRefPurge(6L, 202L, 10L, "kerr", 50L, HealthStatus.ONLINE);
        doThrow(new RuntimeException("boom")).when(storageAdapter).delete(cfg, "kerr");
        RecyclePurgeResponse resErr = purgeService.purge(new RecyclePurgeRequest(List.of(6L)));
        assertThat(resErr).isEqualTo(new RecyclePurgeResponse(1, 0, 0L, 1));
        verify(storageSourceMapper).update(isNull(), any());
    }

    /**
     * 验证非法参数、非顶层回收子项、缺失节点及归零对象位于离线/停用源时准确拦截
     */
    @Test
    void shouldRejectInvalidParamsNonTopLevelMissingAndOfflineOrDisabledZeroRefSources() {
        List<Long> oversized = LongStream.rangeClosed(1L, RecyclePurgeRequest.MAX_BATCH_PURGE_SIZE + 1L)
            .boxed().toList();
        assertThatThrownBy(() -> purgeService.purge(null)).isInstanceOf(BusinessException.class);
        for (RecyclePurgeRequest bad : List.of(
            new RecyclePurgeRequest(List.of()),
            new RecyclePurgeRequest(oversized),
            new RecyclePurgeRequest(Arrays.asList(1L, null)),
            new RecyclePurgeRequest(List.of(0L))
        )) {
            assertError(bad, ErrorCode.BAD_REQUEST);
        }
        verifyNoInteractions(virtualNodeMapper, fileObjectMapper, storageSourceMapper);

        when(virtualNodeMapper.selectRecycledSubtreeFileObjectIds(List.of(9L))).thenReturn(List.of());
        when(virtualNodeMapper.selectRecycledSubtreesForUpdate(List.of(9L), 0L)).thenReturn(List.of());
        assertError(new RecyclePurgeRequest(List.of(9L)), ErrorCode.NOT_FOUND);

        VirtualNode nested = node(8L, 1L, VirtualNodeType.FILE, "n.txt", null);
        when(virtualNodeMapper.selectRecycledSubtreeFileObjectIds(List.of(8L))).thenReturn(List.of());
        when(virtualNodeMapper.selectRecycledSubtreesForUpdate(List.of(8L), 0L)).thenReturn(List.of(nested));
        assertError(new RecyclePurgeRequest(List.of(8L)), ErrorCode.BAD_REQUEST);

        mockSingleZeroRefPurge(11L, 301L, 30L, "koff", 10L, HealthStatus.OFFLINE);
        assertError(new RecyclePurgeRequest(List.of(11L)), ErrorCode.STORAGE_UNAVAILABLE);

        mockSingleZeroRefPurge(12L, 302L, 31L, "kdis", 10L, HealthStatus.DISABLED);
        assertError(new RecyclePurgeRequest(List.of(12L)), ErrorCode.CONFLICT);
        verify(virtualNodeMapper, never()).markPurged(any(), any());
        verifyNoInteractions(storageAdapter);
    }

    /**
     * 验证清空回收站空库幂等且安全跳过并发已移除条目
     */
    @Test
    void shouldEmptyRecycleBinIdempotentlyAndSkipConcurrentlyRemovedItems() {
        when(virtualNodeMapper.selectTopLevelRecycledIds()).thenReturn(List.of());
        assertThat(purgeService.emptyRecycleBin()).isEqualTo(RecyclePurgeResponse.empty());
        verifyNoInteractions(transactionTemplate);

        when(virtualNodeMapper.selectTopLevelRecycledIds()).thenReturn(List.of(1L, 2L));
        VirtualNode existing = node(2L, 0L, VirtualNodeType.DIR, "empty", null);
        when(virtualNodeMapper.selectRecycledSubtreeFileObjectIds(List.of(1L, 2L))).thenReturn(List.of());
        when(virtualNodeMapper.selectRecycledSubtreesForUpdate(List.of(1L, 2L), 0L)).thenReturn(List.of(existing));
        when(virtualNodeMapper.markPurged(eq(2L), any())).thenReturn(1);

        assertThat(purgeService.emptyRecycleBin()).isEqualTo(new RecyclePurgeResponse(1, 0, 0L, 0));
    }

    /**
     * 验证阶段 1 锁后发现未锁定的 {@code RECYCLED} 后代时抛出 {@code 409}，且不执行销毁与物理删盘
     */
    @Test
    void shouldRejectPurgeWithConflictWhenLockedRecycledDescendantsIncomplete() {
        VirtualNode dir = node(1L, 0L, VirtualNodeType.DIR, "docs", null);
        when(virtualNodeMapper.selectRecycledSubtreeFileObjectIds(List.of(1L))).thenReturn(List.of());
        when(virtualNodeMapper.selectRecycledSubtreesForUpdate(List.of(1L), 0L)).thenReturn(List.of(dir));
        when(virtualNodeMapper.selectRecycledDescendantIds(List.of(1L))).thenReturn(List.of(2L));

        assertError(new RecyclePurgeRequest(List.of(1L)), ErrorCode.CONFLICT);
        verify(virtualNodeMapper, never()).markPurged(any(), any());
        verifyNoInteractions(storageAdapter);
    }

    /**
     * 验证清空回收站超过 200 项且跨分片共享对象归零后位于离线或停用源时，在第一片开始前整体拦截
     */
    @Test
    void shouldPrecheckCrossChunkSharedZeroRefSourcesBeforeEmptyRecycleBin() {
        List<Long> topIds = LongStream.rangeClosed(1L, 202L).boxed().toList();
        List<Long> firstChunk = topIds.subList(0, RecyclePurgeRequest.MAX_BATCH_PURGE_SIZE);
        List<Long> secondChunk = topIds.subList(RecyclePurgeRequest.MAX_BATCH_PURGE_SIZE, topIds.size());
        FileObject shared = fileObject(501L, 40L, "k-shared", 64L, 2);

        when(virtualNodeMapper.selectTopLevelRecycledIds()).thenReturn(topIds);
        when(virtualNodeMapper.selectRecycledSubtreeFileObjectIdsAll(firstChunk)).thenReturn(List.of(501L));
        when(virtualNodeMapper.selectRecycledSubtreeFileObjectIdsAll(secondChunk)).thenReturn(List.of(501L));
        when(fileObjectMapper.selectByIds(List.of(501L))).thenReturn(List.of(shared));

        when(storageSourceMapper.selectByIds(List.of(40L))).thenReturn(List.of(source(40L, HealthStatus.OFFLINE)));
        assertThatThrownBy(() -> purgeService.emptyRecycleBin())
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(ErrorCode.STORAGE_UNAVAILABLE);

        when(storageSourceMapper.selectByIds(List.of(40L))).thenReturn(List.of(source(40L, HealthStatus.DISABLED)));
        assertThatThrownBy(() -> purgeService.emptyRecycleBin())
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(ErrorCode.CONFLICT);

        verifyNoInteractions(transactionTemplate, storageAdapter);
    }

    private void mockSingleZeroRefPurge(
        long nodeId, long foId, long srcId, String key, long size, HealthStatus status
    ) {
        VirtualNode n = node(nodeId, 0L, VirtualNodeType.FILE, "f.txt", foId);
        FileObject fo = fileObject(foId, srcId, key, size, 1);
        StorageSource src = source(srcId, status);
        when(virtualNodeMapper.selectRecycledSubtreeFileObjectIds(List.of(nodeId))).thenReturn(List.of(foId));
        when(fileObjectMapper.selectStorageSourceIdsByFileObjectIds(List.of(foId))).thenReturn(List.of(srcId));
        when(storageSourceMapper.selectByIdsForUpdate(List.of(srcId))).thenReturn(List.of(src));
        when(fileObjectMapper.selectByIdsForUpdate(List.of(foId))).thenReturn(List.of(fo));
        when(virtualNodeMapper.selectRecycledSubtreesForUpdate(List.of(nodeId), 0L)).thenReturn(List.of(n));
        lenient().when(virtualNodeMapper.markPurged(eq(nodeId), any())).thenReturn(1);
        lenient().when(fileObjectMapper.decrementRefCount(eq(foId), eq(1), any())).thenReturn(1);
        lenient().when(fileObjectMapper.countNonPurgedVirtualNodes(foId)).thenReturn(0L);
    }

    private void assertError(RecyclePurgeRequest req, ErrorCode code) {
        assertThatThrownBy(() -> purgeService.purge(req))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(code);
    }

    private VirtualNode node(Long id, Long parentId, VirtualNodeType type, String name, Long foId) {
        VirtualNode n = new VirtualNode();
        n.setId(id);
        n.setParentId(parentId);
        n.setNodeType(type);
        n.setName(name);
        n.setLogicalPath("/" + name);
        n.setFileObjectId(foId);
        n.setStatus(VirtualNodeStatus.RECYCLED);
        n.setOriginalParentId(0L);
        return n;
    }

    private FileObject fileObject(Long id, Long sourceId, String key, long size, int refCount) {
        FileObject fo = new FileObject();
        fo.setId(id);
        fo.setStorageSourceId(sourceId);
        fo.setObjectKey(key);
        fo.setFileSize(size);
        fo.setRefCount(refCount);
        return fo;
    }

    private StorageSource source(Long id, HealthStatus status) {
        StorageSource s = new StorageSource();
        s.setId(id);
        s.setName("s-" + id);
        s.setSourceType(StorageType.LOCAL);
        s.setBasePath("/tmp");
        s.setEncryptedConfig(ENC_PLACEHOLDER);
        s.setHealthStatus(status);
        s.setUsedBytes(100L);
        return s;
    }
}
