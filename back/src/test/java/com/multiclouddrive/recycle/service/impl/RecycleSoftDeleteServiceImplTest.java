package com.multiclouddrive.recycle.service.impl;

import com.multiclouddrive.common.api.ErrorCode;
import com.multiclouddrive.common.exception.BusinessException;
import com.multiclouddrive.recycle.dto.RecycleSoftDeleteRequest;
import com.multiclouddrive.recycle.dto.RecycleSoftDeleteResponse;
import com.multiclouddrive.snapshot.model.NodeStateSnapshot;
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
 * {@link RecycleSoftDeleteServiceImpl} 单元测试
 */
@ExtendWith(MockitoExtension.class)
class RecycleSoftDeleteServiceImplTest {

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
     * 被测批量软删除服务
     */
    @InjectMocks
    private RecycleSoftDeleteServiceImpl softDeleteService;

    /**
     * 验证目录软删除级联活跃后代、不触碰历史已回收节点并仅写入顶层 {@code SOFT_DELETE} 快照
     */
    @Test
    void shouldSoftDeleteDirectoryCascadeActiveDescendantsAndRecordSoftDeleteSnapshot() {
        VirtualNode work = dir(10L, 0L, "work", "/work", VirtualNodeStatus.ACTIVE);
        VirtualNode docs = dir(1L, 10L, "docs", "/work/docs", VirtualNodeStatus.ACTIVE);
        VirtualNode year = dir(2L, 1L, "2026", "/work/docs/2026", VirtualNodeStatus.ACTIVE);
        VirtualNode plan = file(3L, 2L, "plan.md", "/work/docs/2026/plan.md", VirtualNodeStatus.ACTIVE);
        VirtualNode oldRecycled = file(4L, 0L, "old.txt", "/work/docs/old.txt", VirtualNodeStatus.RECYCLED);

        when(virtualNodeMapper.selectSubtreeAndAncestorsForUpdate(anyCollection(), anyCollection()))
            .thenReturn(List.of(docs, year, plan, oldRecycled, work));
        when(virtualNodeMapper.selectActiveDescendantIds(List.of(1L))).thenReturn(List.of(2L, 3L));
        when(virtualNodeMapper.markRecycled(any(), any(), any(), any(), any())).thenReturn(1);
        when(operationSnapshotRecorder.recordBatch(eq(OperationType.SOFT_DELETE), any()))
            .thenReturn("batch-del-1");

        RecycleSoftDeleteResponse response = softDeleteService.softDelete(new RecycleSoftDeleteRequest(List.of(1L)));

        assertThat(response).isEqualTo(new RecycleSoftDeleteResponse("batch-del-1", 1, 2));
        verify(virtualNodeMapper).markRecycled(eq(1L), eq(0L), eq(10L), any(Instant.class), any(Instant.class));
        verify(virtualNodeMapper).markRecycled(eq(2L), eq(1L), eq(1L), any(Instant.class), any(Instant.class));
        verify(virtualNodeMapper).markRecycled(eq(3L), eq(2L), eq(2L), any(Instant.class), any(Instant.class));
        verify(virtualNodeMapper, never()).markRecycled(eq(4L), any(), any(), any(), any());

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<NodeChange>> captor = ArgumentCaptor.forClass(List.class);
        verify(operationSnapshotRecorder).recordBatch(eq(OperationType.SOFT_DELETE), captor.capture());
        assertThat(captor.getValue()).hasSize(1);
        NodeChange change = captor.getValue().getFirst();
        assertThat(change.targetNodeId()).isEqualTo(1L);
        assertThat(change.beforeState().status()).isEqualTo(VirtualNodeStatus.ACTIVE);
        assertThat(change.beforeState().parentId()).isEqualTo(10L);
        assertThat(change.beforeState().originalParentId()).isNull();
        assertThat(change.beforeState().deletedAt()).isNull();
        NodeStateSnapshot after = change.afterState();
        assertThat(after.status()).isEqualTo(VirtualNodeStatus.RECYCLED);
        assertThat(after.parentId()).isZero();
        assertThat(after.originalParentId()).isEqualTo(10L);
        assertThat(after.logicalPath()).isEqualTo("/work/docs");
        assertThat(after.deletedAt()).isNotNull();
    }

    /**
     * 验证父子同选自动收敛与重复 ID 去重，避免重复写入快照
     */
    @Test
    void shouldConvergeParentAndChildSelectionsAndDeduplicateNodeIds() {
        VirtualNode parentDir = dir(1L, 0L, "docs", "/docs", VirtualNodeStatus.ACTIVE);
        VirtualNode subDir = dir(2L, 1L, "sub", "/docs/sub", VirtualNodeStatus.ACTIVE);
        VirtualNode childFile = file(3L, 2L, "a.txt", "/docs/sub/a.txt", VirtualNodeStatus.ACTIVE);
        VirtualNode siblingFile = file(5L, 0L, "b.txt", "/b.txt", VirtualNodeStatus.ACTIVE);

        when(virtualNodeMapper.selectSubtreeAndAncestorsForUpdate(anyCollection(), anyCollection()))
            .thenReturn(List.of(parentDir, subDir, childFile, siblingFile));
        when(virtualNodeMapper.selectActiveDescendantIds(List.of(1L))).thenReturn(List.of(2L, 3L));
        when(virtualNodeMapper.markRecycled(any(), any(), any(), any(), any())).thenReturn(1);
        when(operationSnapshotRecorder.recordBatch(eq(OperationType.SOFT_DELETE), any()))
            .thenReturn("batch-converge");

        RecycleSoftDeleteResponse response = softDeleteService.softDelete(
            new RecycleSoftDeleteRequest(List.of(3L, 2L, 1L, 1L, 5L))
        );

        assertThat(response).isEqualTo(new RecycleSoftDeleteResponse("batch-converge", 2, 2));
        verify(virtualNodeMapper).markRecycled(eq(1L), eq(0L), eq(0L), any(Instant.class), any(Instant.class));
        verify(virtualNodeMapper).markRecycled(eq(5L), eq(0L), eq(0L), any(Instant.class), any(Instant.class));
        verify(virtualNodeMapper).markRecycled(eq(2L), eq(1L), eq(1L), any(Instant.class), any(Instant.class));
        verify(virtualNodeMapper).markRecycled(eq(3L), eq(2L), eq(2L), any(Instant.class), any(Instant.class));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<NodeChange>> captor = ArgumentCaptor.forClass(List.class);
        verify(operationSnapshotRecorder).recordBatch(eq(OperationType.SOFT_DELETE), captor.capture());
        assertThat(captor.getValue())
            .extracting(NodeChange::targetNodeId)
            .containsExactly(1L, 5L);
    }

    /**
     * 验证支持 {@code DEDUP_CLEAN} 查重清理复用入口并拒绝其他不支持的操作类型
     */
    @Test
    void shouldSupportDedupCleanAndRejectUnsupportedOperationTypes() {
        VirtualNode target = file(20L, 0L, "dup.bin", "/dup.bin", VirtualNodeStatus.ACTIVE);
        when(virtualNodeMapper.selectSubtreeAndAncestorsForUpdate(List.of(20L), List.of(20L)))
            .thenReturn(List.of(target));
        when(virtualNodeMapper.markRecycled(eq(20L), eq(0L), eq(0L), any(Instant.class), any(Instant.class)))
            .thenReturn(1);
        when(operationSnapshotRecorder.recordBatch(eq(OperationType.DEDUP_CLEAN), any()))
            .thenReturn("batch-dedup-1");

        RecycleSoftDeleteResponse response = softDeleteService.softDeleteNodes(List.of(20L), OperationType.DEDUP_CLEAN);

        assertThat(response).isEqualTo(new RecycleSoftDeleteResponse("batch-dedup-1", 1, 0));
        verify(virtualNodeMapper, never()).selectActiveDescendantIds(anyCollection());

        for (OperationType invalidType : Arrays.asList(
            null, OperationType.MOVE, OperationType.RENAME, OperationType.RESTORE
        )) {
            assertThatThrownBy(() -> softDeleteService.softDeleteNodes(List.of(20L), invalidType))
                .isInstanceOf(BusinessException.class)
                .extracting(ex -> ((BusinessException) ex).getErrorCode())
                .isEqualTo(ErrorCode.BAD_REQUEST);
        }
    }

    /**
     * 验证非法批量软删除参数在访问数据库前被 400 拦截
     */
    @Test
    void shouldRejectInvalidSoftDeleteArgumentsWithoutTouchingDependencies() {
        List<Long> oversized = LongStream.rangeClosed(1L, RecycleSoftDeleteRequest.MAX_BATCH_DELETE_SIZE + 1L)
            .boxed().toList();
        List<List<Long>> invalidLists = new ArrayList<>();
        invalidLists.add(null);
        invalidLists.add(List.of());
        invalidLists.add(oversized);
        invalidLists.add(Arrays.asList(1L, null));
        invalidLists.add(List.of(0L));
        invalidLists.add(List.of(-1L));

        assertThatThrownBy(() -> softDeleteService.softDelete(null))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(ErrorCode.BAD_REQUEST);
        for (List<Long> ids : invalidLists) {
            assertThatThrownBy(() -> softDeleteService.softDeleteNodes(ids, OperationType.SOFT_DELETE))
                .isInstanceOf(BusinessException.class)
                .extracting(ex -> ((BusinessException) ex).getErrorCode())
                .isEqualTo(ErrorCode.BAD_REQUEST);
        }
        verifyNoInteractions(virtualNodeMapper, operationSnapshotRecorder);
    }

    /**
     * 验证节点缺失、非活跃状态、祖先链断裂、并发新增后代与并发状态变更均精准拦截且不写快照
     */
    @Test
    void shouldRejectMissingNonActiveBrokenChainAndConcurrentModifications() {
        when(virtualNodeMapper.selectSubtreeAndAncestorsForUpdate(List.of(99L), List.of(99L))).thenReturn(List.of());
        assertError(List.of(99L), ErrorCode.NOT_FOUND);

        VirtualNode recycled = file(30L, 0L, "r.txt", "/r.txt", VirtualNodeStatus.RECYCLED);
        when(virtualNodeMapper.selectSubtreeAndAncestorsForUpdate(List.of(30L), List.of(30L)))
            .thenReturn(List.of(recycled));
        assertError(List.of(30L), ErrorCode.NOT_FOUND);

        VirtualNode purged = file(31L, 0L, "p.txt", "/p.txt", VirtualNodeStatus.PURGED);
        when(virtualNodeMapper.selectSubtreeAndAncestorsForUpdate(List.of(31L), List.of(31L)))
            .thenReturn(List.of(purged));
        assertError(List.of(31L), ErrorCode.NOT_FOUND);

        VirtualNode orphan = file(32L, 888L, "o.txt", "/missing/o.txt", VirtualNodeStatus.ACTIVE);
        when(virtualNodeMapper.selectSubtreeAndAncestorsForUpdate(List.of(32L), List.of(32L)))
            .thenReturn(List.of(orphan));
        assertError(List.of(32L), ErrorCode.NOT_FOUND);

        VirtualNode dir = dir(40L, 0L, "dir", "/dir", VirtualNodeStatus.ACTIVE);
        when(virtualNodeMapper.selectSubtreeAndAncestorsForUpdate(List.of(40L), List.of(40L)))
            .thenReturn(List.of(dir));
        when(virtualNodeMapper.selectActiveDescendantIds(List.of(40L))).thenReturn(List.of(41L));
        assertError(List.of(40L), ErrorCode.CONFLICT);

        VirtualNode raceFile = file(50L, 0L, "race.txt", "/race.txt", VirtualNodeStatus.ACTIVE);
        when(virtualNodeMapper.selectSubtreeAndAncestorsForUpdate(List.of(50L), List.of(50L)))
            .thenReturn(List.of(raceFile));
        when(virtualNodeMapper.markRecycled(eq(50L), eq(0L), eq(0L), any(Instant.class), any(Instant.class)))
            .thenReturn(0);
        assertError(List.of(50L), ErrorCode.CONFLICT);

        verifyNoInteractions(operationSnapshotRecorder);
    }

    private void assertError(List<Long> nodeIds, ErrorCode expectedCode) {
        assertThatThrownBy(() -> softDeleteService.softDelete(new RecycleSoftDeleteRequest(nodeIds)))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(expectedCode);
    }

    private VirtualNode dir(Long id, Long parentId, String name, String path, VirtualNodeStatus status) {
        VirtualNode node = new VirtualNode();
        node.setId(id);
        node.setParentId(parentId);
        node.setNodeType(VirtualNodeType.DIR);
        node.setName(name);
        node.setLogicalPath(path);
        node.setStatus(status);
        node.setCreatedAt(BASE_TIME);
        node.setUpdatedAt(BASE_TIME);
        return node;
    }

    private VirtualNode file(Long id, Long parentId, String name, String path, VirtualNodeStatus status) {
        VirtualNode node = dir(id, parentId, name, path, status);
        node.setNodeType(VirtualNodeType.FILE);
        node.setFileObjectId(status == VirtualNodeStatus.PURGED ? null : id + 1000L);
        return node;
    }
}
