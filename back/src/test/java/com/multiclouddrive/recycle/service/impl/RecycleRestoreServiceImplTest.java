package com.multiclouddrive.recycle.service.impl;

import com.multiclouddrive.common.api.ErrorCode;
import com.multiclouddrive.common.exception.BusinessException;
import com.multiclouddrive.recycle.dto.RecycleRestoreRequest;
import com.multiclouddrive.recycle.dto.RecycleRestoreResponse;
import com.multiclouddrive.recycle.service.RecycleRestoreService;
import com.multiclouddrive.snapshot.model.OperationType;
import com.multiclouddrive.snapshot.service.OperationSnapshotRecorder;
import com.multiclouddrive.snapshot.service.OperationSnapshotRecorder.NodeChange;
import com.multiclouddrive.vfs.entity.VirtualNode;
import com.multiclouddrive.vfs.mapper.VirtualNodeMapper;
import com.multiclouddrive.vfs.model.VirtualNodeStatus;
import com.multiclouddrive.vfs.model.VirtualNodeType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;

import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.LongStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * {@link RecycleRestoreServiceImpl} 单元测试
 */
@ExtendWith(MockitoExtension.class)
class RecycleRestoreServiceImplTest {

    /**
     * 测试基准时间戳
     */
    private static final Instant BASE_TIME = Instant.parse("2026-12-29T06:00:00Z");

    /**
     * 虚拟节点 Mapper 模拟对象
     */
    @Mock
    private VirtualNodeMapper virtualNodeMapper;

    /**
     * 操作快照记录服务模拟对象
     */
    @Mock
    private OperationSnapshotRecorder operationSnapshotRecorder;

    /**
     * Spring 事件发布器模拟对象
     */
    @Mock
    private ApplicationEventPublisher applicationEventPublisher;

    /**
     * 被测回收站还原服务
     */
    @InjectMocks
    private RecycleRestoreServiceImpl recycleRestoreService;

    /**
     * 验证原父目录改名后还原目录按实时父路径重算全子树并写入单条 {@code RESTORE} 快照
     */
    @Test
    void shouldRestoreDirectoryToRenamedOriginalParentCascadeDescendantsAndRecordSnapshot() {
        VirtualNode renamedParent = activeDir(10L, 0L, "archive", "/archive");
        VirtualNode docs = recycledDir(1L, 0L, "docs", "/work/docs", 10L);
        VirtualNode sub = recycledDir(2L, 1L, "sub", "/work/docs/sub", 1L);
        VirtualNode file = recycledFile(3L, 2L, "a.txt", "/work/docs/sub/a.txt", 2L);

        when(virtualNodeMapper.selectRecycledSubtreesForUpdate(List.of(1L), null))
            .thenReturn(List.of(docs, sub, file, renamedParent));
        when(virtualNodeMapper.selectActiveNamesByParentId(10L)).thenReturn(List.of());
        when(virtualNodeMapper.markRestored(any(), any(), any(), any())).thenReturn(1);
        when(operationSnapshotRecorder.recordBatch(eq(OperationType.RESTORE), any())).thenReturn("batch-rst-1");

        RecycleRestoreResponse resp = recycleRestoreService.restore(new RecycleRestoreRequest(List.of(1L), null));

        assertThat(resp.batchId()).isEqualTo("batch-rst-1");
        assertThat(resp.restoredCount()).isEqualTo(1);
        assertThat(resp.cascadedDescendantCount()).isEqualTo(2);
        assertThat(resp.fallbackToRootCount()).isZero();
        assertThat(resp.items().getFirst().logicalPath()).isEqualTo("/archive/docs");
        assertThat(resp.items().getFirst().fallbackToRoot()).isFalse();

        verify(virtualNodeMapper).markRestored(eq(1L), eq(10L), eq("/archive/docs"), any(Instant.class));
        verify(virtualNodeMapper).markRestored(eq(2L), eq(1L), eq("/archive/docs/sub"), any(Instant.class));
        verify(virtualNodeMapper).markRestored(eq(3L), eq(2L), eq("/archive/docs/sub/a.txt"), any(Instant.class));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<NodeChange>> captor = ArgumentCaptor.forClass(List.class);
        verify(operationSnapshotRecorder).recordBatch(eq(OperationType.RESTORE), captor.capture());
        assertThat(captor.getValue()).hasSize(1);
        NodeChange change = captor.getValue().getFirst();
        assertThat(change.beforeState().status()).isEqualTo(VirtualNodeStatus.RECYCLED);
        assertThat(change.beforeState().originalParentId()).isEqualTo(10L);
        assertThat(change.beforeState().deletedAt()).isEqualTo(BASE_TIME);
        assertThat(change.afterState().status()).isEqualTo(VirtualNodeStatus.ACTIVE);
        assertThat(change.afterState().parentId()).isEqualTo(10L);
        assertThat(change.afterState().logicalPath()).isEqualTo("/archive/docs");
        assertThat(change.afterState().originalParentId()).isNull();
        assertThat(change.afterState().deletedAt()).isNull();
        verify(applicationEventPublisher).publishEvent(new RecycleRestoreService.NodesRestoredEvent(List.of(3L)));
    }

    /**
     * 验证原父目录失效时自动回退根目录，并支持显式指定目标活跃目录及重复 ID 去重
     */
    @Test
    void shouldFallbackToRootWhenOriginalParentUnavailableAndSupportExplicitTargetParent() {
        VirtualNode fallbackFile = recycledFile(5L, 0L, "lost.txt", "/gone/lost.txt", 99L);
        when(virtualNodeMapper.selectRecycledSubtreesForUpdate(List.of(5L), null)).thenReturn(List.of(fallbackFile));
        when(virtualNodeMapper.selectActiveNamesByParentId(0L)).thenReturn(List.of());
        when(virtualNodeMapper.markRestored(eq(5L), eq(0L), eq("/lost.txt"), any(Instant.class))).thenReturn(1);
        when(operationSnapshotRecorder.recordBatch(eq(OperationType.RESTORE), any())).thenReturn("batch-fb");

        RecycleRestoreResponse fallback = recycleRestoreService.restore(new RecycleRestoreRequest(List.of(5L, 5L), null));
        assertThat(fallback.restoredCount()).isEqualTo(1);
        assertThat(fallback.fallbackToRootCount()).isEqualTo(1);
        assertThat(fallback.items().getFirst().parentId()).isZero();
        assertThat(fallback.items().getFirst().logicalPath()).isEqualTo("/lost.txt");
        assertThat(fallback.items().getFirst().fallbackToRoot()).isTrue();

        VirtualNode dest = activeDir(20L, 0L, "dest", "/dest");
        when(virtualNodeMapper.selectRecycledSubtreesForUpdate(List.of(5L), 20L)).thenReturn(List.of(fallbackFile, dest));
        when(virtualNodeMapper.selectActiveNamesByParentId(20L)).thenReturn(List.of());
        when(virtualNodeMapper.markRestored(eq(5L), eq(20L), eq("/dest/lost.txt"), any(Instant.class))).thenReturn(1);
        when(operationSnapshotRecorder.recordBatch(eq(OperationType.RESTORE), any())).thenReturn("batch-exp");

        RecycleRestoreResponse explicit = recycleRestoreService.restore(new RecycleRestoreRequest(List.of(5L), 20L));
        assertThat(explicit.fallbackToRootCount()).isZero();
        assertThat(explicit.items().getFirst().logicalPath()).isEqualTo("/dest/lost.txt");
        assertThat(explicit.items().getFirst().fallbackToRoot()).isFalse();
    }

    /**
     * 验证非法参数、缺失或非回收态节点、非顶层回收子节点与非法显式目标均被准确拦截
     */
    @Test
    void shouldRejectNonTopLevelRecycledChildMissingNodeAndInvalidExplicitTarget() {
        List<Long> oversized = LongStream.rangeClosed(1L, RecycleRestoreRequest.MAX_BATCH_RESTORE_SIZE + 1L)
            .boxed().toList();
        assertThatThrownBy(() -> recycleRestoreService.restore(null)).isInstanceOf(BusinessException.class);
        for (RecycleRestoreRequest bad : List.of(
            new RecycleRestoreRequest(List.of(), null),
            new RecycleRestoreRequest(oversized, null),
            new RecycleRestoreRequest(Arrays.asList(1L, null), null),
            new RecycleRestoreRequest(List.of(0L), null),
            new RecycleRestoreRequest(List.of(1L), -1L)
        )) {
            assertThatThrownBy(() -> recycleRestoreService.restore(bad))
                .isInstanceOf(BusinessException.class)
                .extracting(ex -> ((BusinessException) ex).getErrorCode())
                .isEqualTo(ErrorCode.BAD_REQUEST);
        }
        verifyNoInteractions(virtualNodeMapper, operationSnapshotRecorder);

        when(virtualNodeMapper.selectRecycledSubtreesForUpdate(anyCollection(), any())).thenReturn(List.of());
        assertError(new RecycleRestoreRequest(List.of(99L), null), ErrorCode.NOT_FOUND);

        VirtualNode active = activeDir(1L, 0L, "a", "/a");
        when(virtualNodeMapper.selectRecycledSubtreesForUpdate(List.of(1L), null)).thenReturn(List.of(active));
        assertError(new RecycleRestoreRequest(List.of(1L), null), ErrorCode.NOT_FOUND);

        VirtualNode nestedChild = recycledFile(2L, 10L, "child.txt", "/dir/child.txt", 10L);
        when(virtualNodeMapper.selectRecycledSubtreesForUpdate(List.of(2L), null)).thenReturn(List.of(nestedChild));
        assertError(new RecycleRestoreRequest(List.of(2L), null), ErrorCode.BAD_REQUEST);

        VirtualNode top = recycledFile(3L, 0L, "top.txt", "/top.txt", 0L);
        VirtualNode fileAsTarget = activeDir(30L, 0L, "f.txt", "/f.txt");
        fileAsTarget.setNodeType(VirtualNodeType.FILE);
        when(virtualNodeMapper.selectRecycledSubtreesForUpdate(List.of(3L), 30L)).thenReturn(List.of(top, fileAsTarget));
        assertError(new RecycleRestoreRequest(List.of(3L), 30L), ErrorCode.BAD_REQUEST);

        when(virtualNodeMapper.selectRecycledSubtreesForUpdate(List.of(3L), 404L)).thenReturn(List.of(top));
        assertError(new RecycleRestoreRequest(List.of(3L), 404L), ErrorCode.NOT_FOUND);
        verifyNoInteractions(operationSnapshotRecorder);
    }

    /**
     * 验证目标重名、批内同名、后代路径超 2048 字符与并发唯一键冲突均在提交前拦截且不写快照
     */
    @Test
    void shouldRejectTargetNameConflictBatchConflictOverlongDescendantPathAndUniqueRace() {
        VirtualNode a = recycledFile(1L, 0L, "dup.txt", "/d1/dup.txt", 91L);
        VirtualNode b = recycledFile(2L, 0L, "dup.txt", "/d2/dup.txt", 92L);
        when(virtualNodeMapper.selectRecycledSubtreesForUpdate(List.of(1L, 2L), null)).thenReturn(List.of(a, b));
        assertError(new RecycleRestoreRequest(List.of(1L, 2L), null), ErrorCode.CONFLICT);

        when(virtualNodeMapper.selectRecycledSubtreesForUpdate(List.of(1L), null)).thenReturn(List.of(a));
        when(virtualNodeMapper.selectActiveNamesByParentId(0L)).thenReturn(List.of("dup.txt"));
        assertError(new RecycleRestoreRequest(List.of(1L), null), ErrorCode.CONFLICT);

        when(virtualNodeMapper.selectActiveNamesByParentId(0L)).thenReturn(List.of());
        when(virtualNodeMapper.markRestored(eq(1L), eq(0L), eq("/dup.txt"), any(Instant.class)))
            .thenThrow(new DataIntegrityViolationException("unique", new SQLException("dup", "23505")));
        assertError(new RecycleRestoreRequest(List.of(1L), null), ErrorCode.CONFLICT);

        String seg = "s".repeat(220);
        StringBuilder path = new StringBuilder();
        VirtualNode dest = activeDir(50L, 0L, "dest", "/dest");
        VirtualNode root = recycledDir(60L, 0L, seg, "/" + seg, 0L);
        List<VirtualNode> locked = new ArrayList<>(List.of(dest, root));
        long prev = 60L;
        for (int i = 0; i < 9; i++) {
            long id = 70L + i;
            path.append('/').append(seg);
            locked.add(recycledDir(id, prev, seg, path.toString(), prev));
            prev = id;
        }
        when(virtualNodeMapper.selectRecycledSubtreesForUpdate(List.of(60L), 50L)).thenReturn(locked);
        assertError(new RecycleRestoreRequest(List.of(60L), 50L), ErrorCode.BAD_REQUEST);
        verifyNoInteractions(operationSnapshotRecorder);
    }

    /**
     * 验证锁后发现漏锁的 {@code RECYCLED} 后代时抛出 {@code 409}，且不执行还原与快照记录
     */
    @Test
    void shouldRejectRestoreWithConflictWhenLockedRecycledDescendantsIncomplete() {
        VirtualNode docs = recycledDir(1L, 0L, "docs", "/docs", 0L);
        when(virtualNodeMapper.selectRecycledSubtreesForUpdate(List.of(1L), null)).thenReturn(List.of(docs));
        when(virtualNodeMapper.selectRecycledDescendantIds(List.of(1L))).thenReturn(List.of(2L));

        assertError(new RecycleRestoreRequest(List.of(1L), null), ErrorCode.CONFLICT);
        verify(virtualNodeMapper, never()).markRestored(any(), any(), any(), any());
        verifyNoInteractions(operationSnapshotRecorder);
    }

    /**
     * 验证并发移动导致原父目录或显式目标上级祖先漏锁时抛出 {@code 409}，而非误回退根目录或误报 {@code 404}；
     * 库中确认已非活跃目录时仍正常回退根目录
     */
    @Test
    void shouldRejectUnlockedActiveAncestorWithConflictAndKeepFallbackForRecycledParent() {
        VirtualNode file = recycledFile(1L, 0L, "a.txt", "/work/a.txt", 10L);
        VirtualNode liveParent = activeDir(10L, 0L, "work", "/work");
        when(virtualNodeMapper.selectRecycledSubtreesForUpdate(List.of(1L), null)).thenReturn(List.of(file));
        when(virtualNodeMapper.selectById(10L)).thenReturn(liveParent);
        assertError(new RecycleRestoreRequest(List.of(1L), null), ErrorCode.CONFLICT);

        VirtualNode explicitTarget = activeDir(20L, 30L, "sub", "/archive/sub");
        VirtualNode liveGrandParent = activeDir(30L, 0L, "archive", "/archive");
        when(virtualNodeMapper.selectRecycledSubtreesForUpdate(List.of(1L), 20L))
            .thenReturn(List.of(file, explicitTarget));
        when(virtualNodeMapper.selectById(30L)).thenReturn(liveGrandParent);
        assertError(new RecycleRestoreRequest(List.of(1L), 20L), ErrorCode.CONFLICT);

        VirtualNode recycledParent = recycledDir(10L, 0L, "work", "/work", 0L);
        when(virtualNodeMapper.selectRecycledSubtreesForUpdate(List.of(1L), null)).thenReturn(List.of(file));
        when(virtualNodeMapper.selectById(10L)).thenReturn(recycledParent);
        when(virtualNodeMapper.selectActiveNamesByParentId(0L)).thenReturn(List.of());
        when(virtualNodeMapper.markRestored(eq(1L), eq(0L), eq("/a.txt"), any(Instant.class))).thenReturn(1);
        when(operationSnapshotRecorder.recordBatch(eq(OperationType.RESTORE), any())).thenReturn("batch-fb-live");

        RecycleRestoreResponse fallback = recycleRestoreService.restore(new RecycleRestoreRequest(List.of(1L), null));
        assertThat(fallback.fallbackToRootCount()).isEqualTo(1);
        assertThat(fallback.items().getFirst().parentId()).isZero();
    }

    private void assertError(RecycleRestoreRequest req, ErrorCode code) {
        assertThatThrownBy(() -> recycleRestoreService.restore(req))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(code);
    }

    private VirtualNode activeDir(Long id, Long parentId, String name, String path) {
        VirtualNode n = new VirtualNode();
        n.setId(id);
        n.setParentId(parentId);
        n.setNodeType(VirtualNodeType.DIR);
        n.setName(name);
        n.setLogicalPath(path);
        n.setStatus(VirtualNodeStatus.ACTIVE);
        n.setCreatedAt(BASE_TIME);
        n.setUpdatedAt(BASE_TIME);
        return n;
    }

    private VirtualNode recycledDir(Long id, Long parentId, String name, String path, Long origParentId) {
        VirtualNode n = activeDir(id, parentId, name, path);
        n.setStatus(VirtualNodeStatus.RECYCLED);
        n.setOriginalParentId(origParentId);
        n.setDeletedAt(BASE_TIME);
        return n;
    }

    private VirtualNode recycledFile(Long id, Long parentId, String name, String path, Long origParentId) {
        VirtualNode n = recycledDir(id, parentId, name, path, origParentId);
        n.setNodeType(VirtualNodeType.FILE);
        n.setFileObjectId(id + 1000L);
        return n;
    }
}
