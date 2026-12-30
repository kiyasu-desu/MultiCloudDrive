package com.multiclouddrive.snapshot.service.impl;

import com.multiclouddrive.common.api.ErrorCode;
import com.multiclouddrive.common.exception.BusinessException;
import com.multiclouddrive.dedup.mapper.DedupGroupItemMapper;
import com.multiclouddrive.dedup.model.DedupItemActionStatus;
import com.multiclouddrive.snapshot.dto.SnapshotRollbackResponse;
import com.multiclouddrive.snapshot.entity.OperationSnapshot;
import com.multiclouddrive.snapshot.mapper.OperationSnapshotMapper;
import com.multiclouddrive.snapshot.model.NodeLatestSnapshotProjection;
import com.multiclouddrive.snapshot.model.NodeStateSnapshot;
import com.multiclouddrive.snapshot.model.OperationType;
import com.multiclouddrive.snapshot.model.SnapshotStatus;
import com.multiclouddrive.vfs.entity.VirtualNode;
import com.multiclouddrive.vfs.mapper.VirtualNodeMapper;
import com.multiclouddrive.vfs.model.VirtualNodeStatus;
import com.multiclouddrive.vfs.model.VirtualNodeType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link OperationSnapshotRollbackServiceImpl} 单元测试
 */
@ExtendWith(MockitoExtension.class)
class OperationSnapshotRollbackServiceImplTest {

    /**
     * 模拟的操作快照 Mapper
     */
    @Mock
    private OperationSnapshotMapper operationSnapshotMapper;

    /**
     * 模拟的虚拟节点 Mapper
     */
    @Mock
    private VirtualNodeMapper virtualNodeMapper;

    /**
     * 模拟的冗余簇成员 Mapper
     */
    @Mock
    private DedupGroupItemMapper dedupGroupItemMapper;

    /**
     * 待测回滚服务实现
     */
    @InjectMocks
    private OperationSnapshotRollbackServiceImpl service;

    /**
     * 验证空白/不存在 404 与已回滚 409
     */
    @Test
    void shouldRejectMissingAndRolledBackBatches() {
        assertThatThrownBy(() -> service.rollbackBatch("  "))
            .isInstanceOf(BusinessException.class).extracting("errorCode").isEqualTo(ErrorCode.NOT_FOUND);

        when(operationSnapshotMapper.selectByBatchIdForUpdate("missing")).thenReturn(List.of());
        assertThatThrownBy(() -> service.rollbackBatch("missing"))
            .isInstanceOf(BusinessException.class).extracting("errorCode").isEqualTo(ErrorCode.NOT_FOUND);

        OperationSnapshot rolled = snap(1L, "b-rb", OperationType.RENAME, 10L, SnapshotStatus.ROLLED_BACK,
            state(VirtualNodeType.DIR, 0L, "a"), state(VirtualNodeType.DIR, 0L, "b"));
        when(operationSnapshotMapper.selectByBatchIdForUpdate("b-rb")).thenReturn(List.of(rolled));
        assertThatThrownBy(() -> service.rollbackBatch("b-rb"))
            .isInstanceOf(BusinessException.class).extracting("errorCode").isEqualTo(ErrorCode.CONFLICT);
    }

    /**
     * 验证公共一致性校验拦截 PURGED、更新 COMMITTED 快照及状态不一致
     */
    @Test
    void shouldRejectPurgedNewerSnapshotAndStateMismatch() {
        OperationSnapshot s = snap(10L, "b-1", OperationType.RENAME, 10L, SnapshotStatus.COMMITTED,
            state(VirtualNodeType.FILE, 0L, "old.txt"), state(VirtualNodeType.FILE, 0L, "new.txt"));
        when(operationSnapshotMapper.selectByBatchIdForUpdate("b-1")).thenReturn(List.of(s));

        VirtualNode purged = node(10L, 0L, VirtualNodeType.FILE, "new.txt", "/new.txt", VirtualNodeStatus.PURGED);
        when(virtualNodeMapper.selectSubtreeAndAncestorsForUpdate(anyCollection(), anyCollection())).thenReturn(List.of(purged));
        assertThatThrownBy(() -> service.rollbackBatch("b-1"))
            .isInstanceOf(BusinessException.class).extracting("errorCode").isEqualTo(ErrorCode.CONFLICT);

        VirtualNode active = node(10L, 0L, VirtualNodeType.FILE, "new.txt", "/new.txt", VirtualNodeStatus.ACTIVE);
        when(virtualNodeMapper.selectSubtreeAndAncestorsForUpdate(anyCollection(), anyCollection())).thenReturn(List.of(active));
        when(operationSnapshotMapper.selectLatestCommittedSnapshotIds(anyCollection())).thenReturn(List.of(latest(10L, 11L)));
        assertThatThrownBy(() -> service.rollbackBatch("b-1"))
            .isInstanceOf(BusinessException.class).extracting("errorCode").isEqualTo(ErrorCode.CONFLICT);

        VirtualNode renamed = node(10L, 0L, VirtualNodeType.FILE, "other.txt", "/other.txt", VirtualNodeStatus.ACTIVE);
        when(virtualNodeMapper.selectSubtreeAndAncestorsForUpdate(anyCollection(), anyCollection())).thenReturn(List.of(renamed));
        when(operationSnapshotMapper.selectLatestCommittedSnapshotIds(anyCollection())).thenReturn(List.of(latest(10L, 10L)));
        assertThatThrownBy(() -> service.rollbackBatch("b-1"))
            .isInstanceOf(BusinessException.class).extracting("errorCode").isEqualTo(ErrorCode.CONFLICT);
    }

    /**
     * 验证 RENAME 目录级联回滚（按父目录实时路径重算）、重名冲突与并发标记行数不符
     */
    @Test
    void shouldRollbackRenameWithLiveParentPathAndDetectConflicts() {
        OperationSnapshot s = snap(20L, "b-ren", OperationType.RENAME, 2L, SnapshotStatus.COMMITTED,
            state(VirtualNodeType.DIR, 1L, "old"), state(VirtualNodeType.DIR, 1L, "new"));
        VirtualNode parent = node(1L, 0L, VirtualNodeType.DIR, "p-renamed", "/p-renamed", VirtualNodeStatus.ACTIVE);
        VirtualNode dir = node(2L, 1L, VirtualNodeType.DIR, "new", "/p-renamed/new", VirtualNodeStatus.ACTIVE);
        VirtualNode child = node(3L, 2L, VirtualNodeType.FILE, "f.txt", "/p-renamed/new/f.txt", VirtualNodeStatus.ACTIVE);

        when(operationSnapshotMapper.selectByBatchIdForUpdate("b-ren")).thenReturn(List.of(s));
        when(virtualNodeMapper.selectSubtreeAndAncestorsForUpdate(anyCollection(), anyCollection())).thenReturn(List.of(parent, dir, child));
        when(operationSnapshotMapper.selectLatestCommittedSnapshotIds(anyCollection())).thenReturn(List.of(latest(2L, 20L)));
        when(virtualNodeMapper.selectActiveDescendantIds(List.of(2L))).thenReturn(List.of(3L));
        when(virtualNodeMapper.selectActiveByParentIdAndName(1L, "old")).thenReturn(null);
        when(virtualNodeMapper.updateLocationAndPath(eq(2L), eq(1L), eq("old"), eq("/p-renamed/old"), any(Instant.class))).thenReturn(1);
        when(virtualNodeMapper.updateLogicalPath(eq(3L), eq("/p-renamed/old/f.txt"), any(Instant.class))).thenReturn(1);
        when(operationSnapshotMapper.markBatchRolledBack(eq("b-ren"), any(Instant.class))).thenReturn(1);

        SnapshotRollbackResponse resp = service.rollbackBatch("b-ren");
        assertThat(resp.restoredCount()).isEqualTo(1);
        assertThat(resp.cascadedDescendantCount()).isEqualTo(1);
        assertThat(resp.fallbackToRootCount()).isZero();
        verify(virtualNodeMapper).updateLogicalPath(eq(3L), eq("/p-renamed/old/f.txt"), any(Instant.class));

        when(virtualNodeMapper.selectActiveByParentIdAndName(1L, "old"))
            .thenReturn(node(99L, 1L, VirtualNodeType.DIR, "old", "/p-renamed/old", VirtualNodeStatus.ACTIVE));
        assertThatThrownBy(() -> service.rollbackBatch("b-ren"))
            .isInstanceOf(BusinessException.class).extracting("errorCode").isEqualTo(ErrorCode.CONFLICT);

        when(virtualNodeMapper.selectActiveByParentIdAndName(1L, "old")).thenReturn(null);
        when(operationSnapshotMapper.markBatchRolledBack(eq("b-ren"), any(Instant.class))).thenReturn(0);
        assertThatThrownBy(() -> service.rollbackBatch("b-ren"))
            .isInstanceOf(BusinessException.class).extracting("errorCode").isEqualTo(ErrorCode.CONFLICT);
    }

    /**
     * 验证 MOVE 回滚原父目录失效自动回退根目录及成环拦截
     */
    @Test
    void shouldFallbackToRootWhenOriginalParentMissingAndRejectCycle() {
        OperationSnapshot s = snap(30L, "b-mv", OperationType.MOVE, 5L, SnapshotStatus.COMMITTED,
            state(VirtualNodeType.DIR, 9L, "docs"), state(VirtualNodeType.DIR, 2L, "docs"));
        VirtualNode currentParent = node(2L, 0L, VirtualNodeType.DIR, "cur", "/cur", VirtualNodeStatus.ACTIVE);
        VirtualNode dir = node(5L, 2L, VirtualNodeType.DIR, "docs", "/cur/docs", VirtualNodeStatus.ACTIVE);
        VirtualNode child = node(6L, 5L, VirtualNodeType.DIR, "sub", "/cur/docs/sub", VirtualNodeStatus.ACTIVE);

        when(operationSnapshotMapper.selectByBatchIdForUpdate("b-mv")).thenReturn(List.of(s));
        when(virtualNodeMapper.selectSubtreeAndAncestorsForUpdate(anyCollection(), anyCollection()))
            .thenReturn(List.of(currentParent, dir, child));
        when(operationSnapshotMapper.selectLatestCommittedSnapshotIds(anyCollection())).thenReturn(List.of(latest(5L, 30L)));
        when(virtualNodeMapper.selectActiveDescendantIds(anyCollection())).thenReturn(List.of(6L));
        when(virtualNodeMapper.selectActiveByParentIdAndName(0L, "docs")).thenReturn(null);
        when(virtualNodeMapper.updateLocationAndPath(eq(5L), eq(0L), eq("docs"), eq("/docs"), any(Instant.class))).thenReturn(1);
        when(virtualNodeMapper.updateLogicalPath(eq(6L), eq("/docs/sub"), any(Instant.class))).thenReturn(1);
        when(operationSnapshotMapper.markBatchRolledBack(eq("b-mv"), any(Instant.class))).thenReturn(1);

        SnapshotRollbackResponse resp = service.rollbackBatch("b-mv");
        assertThat(resp.fallbackToRootCount()).isEqualTo(1);
        assertThat(resp.cascadedDescendantCount()).isEqualTo(1);

        VirtualNode cycleTarget = node(9L, 5L, VirtualNodeType.DIR, "inside", "/cur/docs/inside", VirtualNodeStatus.ACTIVE);
        when(virtualNodeMapper.selectSubtreeAndAncestorsForUpdate(anyCollection(), anyCollection()))
            .thenReturn(List.of(currentParent, dir, child, cycleTarget));
        when(virtualNodeMapper.selectActiveDescendantIds(anyCollection())).thenReturn(List.of(6L, 9L));
        assertThatThrownBy(() -> service.rollbackBatch("b-mv"))
            .isInstanceOf(BusinessException.class).extracting("errorCode").isEqualTo(ErrorCode.CONFLICT);
    }

    /**
     * 验证 SOFT_DELETE/DEDUP_CLEAN 回滚按实时父路径级联、隔离历史回收节点、失效回退根目录与重名 409
     */
    @Test
    void shouldRollbackSoftDeleteAndDedupCleanWithFallbackAndConflictCheck() {
        OperationSnapshot del = snap(40L, "b-del", OperationType.SOFT_DELETE, 2L, SnapshotStatus.COMMITTED,
            state(VirtualNodeType.DIR, 1L, "docs"),
            new NodeStateSnapshot(VirtualNodeType.DIR, 0L, "docs", "/p/docs", VirtualNodeStatus.RECYCLED, 1L, Instant.now()));
        VirtualNode liveParent = node(1L, 0L, VirtualNodeType.DIR, "p-v2", "/p-v2", VirtualNodeStatus.ACTIVE);
        VirtualNode dir = node(2L, 0L, VirtualNodeType.DIR, "docs", "/p/docs", VirtualNodeStatus.RECYCLED);
        VirtualNode child = node(3L, 2L, VirtualNodeType.FILE, "sub.txt", "/p/docs/sub.txt", VirtualNodeStatus.RECYCLED);
        VirtualNode isolated = node(4L, 0L, VirtualNodeType.FILE, "old.txt", "/p/docs/old.txt", VirtualNodeStatus.RECYCLED);

        when(operationSnapshotMapper.selectByBatchIdForUpdate("b-del")).thenReturn(List.of(del));
        when(virtualNodeMapper.selectRecycledSubtreesForUpdate(anyCollection(), isNull()))
            .thenReturn(List.of(liveParent, dir, child, isolated));
        when(operationSnapshotMapper.selectLatestCommittedSnapshotIds(anyCollection())).thenReturn(List.of(latest(2L, 40L)));
        when(virtualNodeMapper.selectActiveByParentIdAndName(1L, "docs")).thenReturn(null);
        when(virtualNodeMapper.markRestored(eq(2L), eq(1L), eq("/p-v2/docs"), any(Instant.class))).thenReturn(1);
        when(virtualNodeMapper.markRestored(eq(3L), eq(2L), eq("/p-v2/docs/sub.txt"), any(Instant.class))).thenReturn(1);
        when(operationSnapshotMapper.markBatchRolledBack(eq("b-del"), any(Instant.class))).thenReturn(1);

        SnapshotRollbackResponse resp = service.rollbackBatch("b-del");
        assertThat(resp.opType()).isEqualTo(OperationType.SOFT_DELETE);
        assertThat(resp.restoredCount()).isEqualTo(1);
        assertThat(resp.cascadedDescendantCount()).isEqualTo(1);
        assertThat(resp.fallbackToRootCount()).isZero();
        verify(virtualNodeMapper, never()).markRestored(eq(4L), any(), any(), any());

        OperationSnapshot dedup = snap(41L, "b-dd", OperationType.DEDUP_CLEAN, 5L, SnapshotStatus.COMMITTED,
            state(VirtualNodeType.FILE, 99L, "dup.txt"),
            new NodeStateSnapshot(VirtualNodeType.FILE, 0L, "dup.txt", "/gone/dup.txt", VirtualNodeStatus.RECYCLED, 99L, Instant.now()));
        VirtualNode dupNode = node(5L, 0L, VirtualNodeType.FILE, "dup.txt", "/gone/dup.txt", VirtualNodeStatus.RECYCLED);
        when(operationSnapshotMapper.selectByBatchIdForUpdate("b-dd")).thenReturn(List.of(dedup));
        when(virtualNodeMapper.selectRecycledSubtreesForUpdate(anyCollection(), isNull())).thenReturn(List.of(dupNode));
        when(operationSnapshotMapper.selectLatestCommittedSnapshotIds(anyCollection())).thenReturn(List.of(latest(5L, 41L)));
        when(virtualNodeMapper.selectActiveByParentIdAndName(0L, "dup.txt")).thenReturn(null);
        when(virtualNodeMapper.markRestored(eq(5L), eq(0L), eq("/dup.txt"), any(Instant.class))).thenReturn(1);
        when(operationSnapshotMapper.markBatchRolledBack(eq("b-dd"), any(Instant.class))).thenReturn(1);
        SnapshotRollbackResponse ddResp = service.rollbackBatch("b-dd");
        assertThat(ddResp.opType()).isEqualTo(OperationType.DEDUP_CLEAN);
        assertThat(ddResp.fallbackToRootCount()).isEqualTo(1);

        when(virtualNodeMapper.selectActiveByParentIdAndName(0L, "dup.txt"))
            .thenReturn(node(88L, 0L, VirtualNodeType.FILE, "dup.txt", "/dup.txt", VirtualNodeStatus.ACTIVE));
        assertThatThrownBy(() -> service.rollbackBatch("b-dd"))
            .isInstanceOf(BusinessException.class).extracting("errorCode").isEqualTo(ErrorCode.CONFLICT);
    }

    /**
     * 验证 RESTORE 逆向回滚恢复回收态与原路径、目录新增子节点 409 拦截与单文件跳过子节点查询
     */
    @Test
    void shouldRollbackRestoreAndBlockNewerChildren() {
        Instant deletedAt = Instant.parse("2026-12-29T08:00:00Z");
        OperationSnapshot rstDir = snap(50L, "b-rst-d", OperationType.RESTORE, 2L, SnapshotStatus.COMMITTED,
            new NodeStateSnapshot(VirtualNodeType.DIR, 0L, "docs", "/work/docs", VirtualNodeStatus.RECYCLED, 1L, deletedAt),
            state(VirtualNodeType.DIR, 5L, "docs"));
        VirtualNode archive = node(5L, 0L, VirtualNodeType.DIR, "archive", "/archive", VirtualNodeStatus.ACTIVE);
        VirtualNode dir = node(2L, 5L, VirtualNodeType.DIR, "docs", "/archive/docs", VirtualNodeStatus.ACTIVE);
        VirtualNode child = node(3L, 2L, VirtualNodeType.FILE, "sub.txt", "/archive/docs/sub.txt", VirtualNodeStatus.ACTIVE);

        when(operationSnapshotMapper.selectByBatchIdForUpdate("b-rst-d")).thenReturn(List.of(rstDir));
        when(virtualNodeMapper.selectSubtreeAndAncestorsForUpdate(anyCollection(), anyCollection()))
            .thenReturn(List.of(archive, dir, child));
        when(operationSnapshotMapper.selectLatestCommittedSnapshotIds(anyCollection())).thenReturn(List.of(latest(2L, 50L)));
        when(virtualNodeMapper.selectActiveDescendantIds(anyCollection())).thenReturn(List.of(3L));
        when(operationSnapshotMapper.selectRestoreSnapshotIdsWithNewerChildren(List.of(50L))).thenReturn(List.of());
        when(virtualNodeMapper.markRecycledWithPath(eq(2L), eq(0L), eq("/work/docs"), eq(1L), eq(deletedAt), any(Instant.class))).thenReturn(1);
        when(virtualNodeMapper.markRecycledWithPath(eq(3L), eq(2L), eq("/work/docs/sub.txt"), eq(2L), eq(deletedAt), any(Instant.class))).thenReturn(1);
        when(operationSnapshotMapper.markBatchRolledBack(eq("b-rst-d"), any(Instant.class))).thenReturn(1);

        SnapshotRollbackResponse dirResp = service.rollbackBatch("b-rst-d");
        assertThat(dirResp.opType()).isEqualTo(OperationType.RESTORE);
        assertThat(dirResp.restoredCount()).isEqualTo(1);
        assertThat(dirResp.cascadedDescendantCount()).isEqualTo(1);
        assertThat(dirResp.fallbackToRootCount()).isZero();

        when(operationSnapshotMapper.selectRestoreSnapshotIdsWithNewerChildren(List.of(50L))).thenReturn(List.of(50L));
        assertThatThrownBy(() -> service.rollbackBatch("b-rst-d"))
            .isInstanceOf(BusinessException.class).extracting("errorCode").isEqualTo(ErrorCode.CONFLICT);

        OperationSnapshot rstFile = snap(51L, "b-rst-f", OperationType.RESTORE, 6L, SnapshotStatus.COMMITTED,
            new NodeStateSnapshot(VirtualNodeType.FILE, 0L, "f.txt", "/work/f.txt", VirtualNodeStatus.RECYCLED, 1L, deletedAt),
            state(VirtualNodeType.FILE, 0L, "f.txt"));
        VirtualNode fileNode = node(6L, 0L, VirtualNodeType.FILE, "f.txt", "/f.txt", VirtualNodeStatus.ACTIVE);
        when(operationSnapshotMapper.selectByBatchIdForUpdate("b-rst-f")).thenReturn(List.of(rstFile));
        when(virtualNodeMapper.selectSubtreeAndAncestorsForUpdate(anyCollection(), anyCollection())).thenReturn(List.of(fileNode));
        when(operationSnapshotMapper.selectLatestCommittedSnapshotIds(anyCollection())).thenReturn(List.of(latest(6L, 51L)));
        when(virtualNodeMapper.markRecycledWithPath(eq(6L), eq(0L), eq("/work/f.txt"), eq(1L), eq(deletedAt), any(Instant.class))).thenReturn(1);
        when(operationSnapshotMapper.markBatchRolledBack(eq("b-rst-f"), any(Instant.class))).thenReturn(1);

        assertThat(service.rollbackBatch("b-rst-f").restoredCount()).isEqualTo(1);
        verify(operationSnapshotMapper, never()).selectRestoreSnapshotIdsWithNewerChildren(List.of(51L));
    }

    /**
     * 验证 {@code DEDUP_CLEAN} 回滚自动复位关联查重成员为 {@code PENDING}，普通 {@code SOFT_DELETE} 不触碰查重表
     */
    @Test
    void shouldResetDedupItemsOnDedupCleanRollbackOnly() {
        OperationSnapshot cleanSnap = snap(80L, "b-clean", OperationType.DEDUP_CLEAN, 12L, SnapshotStatus.COMMITTED,
            state(VirtualNodeType.FILE, 0L, "dup.bin"),
            new NodeStateSnapshot(VirtualNodeType.FILE, 0L, "dup.bin", "/dup.bin", VirtualNodeStatus.RECYCLED, 0L, Instant.now()));
        VirtualNode recycled = node(12L, 0L, VirtualNodeType.FILE, "dup.bin", "/dup.bin", VirtualNodeStatus.RECYCLED);

        when(operationSnapshotMapper.selectByBatchIdForUpdate("b-clean")).thenReturn(List.of(cleanSnap));
        when(virtualNodeMapper.selectRecycledSubtreesForUpdate(anyCollection(), isNull())).thenReturn(List.of(recycled));
        when(operationSnapshotMapper.selectLatestCommittedSnapshotIds(anyCollection())).thenReturn(List.of(latest(12L, 80L)));
        when(virtualNodeMapper.markRestored(eq(12L), eq(0L), eq("/dup.bin"), any(Instant.class))).thenReturn(1);
        when(operationSnapshotMapper.markBatchRolledBack(eq("b-clean"), any(Instant.class))).thenReturn(1);
        when(dedupGroupItemMapper.selectItemIdsToResetForUpdate(anyCollection())).thenReturn(List.of(101L, 102L));

        SnapshotRollbackResponse cleanResp = service.rollbackBatch("b-clean");
        assertThat(cleanResp.opType()).isEqualTo(OperationType.DEDUP_CLEAN);
        verify(dedupGroupItemMapper).updateActionStatusByIds(List.of(101L, 102L), DedupItemActionStatus.PENDING);

        OperationSnapshot delSnap = snap(81L, "b-del-only", OperationType.SOFT_DELETE, 13L, SnapshotStatus.COMMITTED,
            state(VirtualNodeType.FILE, 0L, "one.bin"),
            new NodeStateSnapshot(VirtualNodeType.FILE, 0L, "one.bin", "/one.bin", VirtualNodeStatus.RECYCLED, 0L, Instant.now()));
        VirtualNode delNode = node(13L, 0L, VirtualNodeType.FILE, "one.bin", "/one.bin", VirtualNodeStatus.RECYCLED);
        when(operationSnapshotMapper.selectByBatchIdForUpdate("b-del-only")).thenReturn(List.of(delSnap));
        when(virtualNodeMapper.selectRecycledSubtreesForUpdate(anyCollection(), isNull())).thenReturn(List.of(delNode));
        when(operationSnapshotMapper.selectLatestCommittedSnapshotIds(anyCollection())).thenReturn(List.of(latest(13L, 81L)));
        when(virtualNodeMapper.markRestored(eq(13L), eq(0L), eq("/one.bin"), any(Instant.class))).thenReturn(1);
        when(operationSnapshotMapper.markBatchRolledBack(eq("b-del-only"), any(Instant.class))).thenReturn(1);

        service.rollbackBatch("b-del-only");
        verify(dedupGroupItemMapper, never()).selectItemIdsToResetForUpdate(eq(java.util.Set.of(13L)));
    }

    /**
     * 验证 SOFT_DELETE 回滚锁后发现漏锁 {@code RECYCLED} 后代时抛出 {@code 409}，且不执行还原与批次标记
     */
    @Test
    void shouldRejectSoftDeleteRollbackWhenLockedRecycledDescendantsIncomplete() {
        OperationSnapshot del = snap(60L, "b-del-inc", OperationType.SOFT_DELETE, 2L, SnapshotStatus.COMMITTED,
            state(VirtualNodeType.DIR, 0L, "docs"),
            new NodeStateSnapshot(VirtualNodeType.DIR, 0L, "docs", "/docs", VirtualNodeStatus.RECYCLED, 0L, Instant.now()));
        VirtualNode dir = node(2L, 0L, VirtualNodeType.DIR, "docs", "/docs", VirtualNodeStatus.RECYCLED);

        when(operationSnapshotMapper.selectByBatchIdForUpdate("b-del-inc")).thenReturn(List.of(del));
        when(virtualNodeMapper.selectRecycledSubtreesForUpdate(anyCollection(), isNull())).thenReturn(List.of(dir));
        when(operationSnapshotMapper.selectLatestCommittedSnapshotIds(anyCollection())).thenReturn(List.of(latest(2L, 60L)));
        when(virtualNodeMapper.selectRecycledDescendantIds(List.of(2L))).thenReturn(List.of(3L));

        assertThatThrownBy(() -> service.rollbackBatch("b-del-inc"))
            .isInstanceOf(BusinessException.class)
            .extracting("errorCode").isEqualTo(ErrorCode.CONFLICT);
        verify(virtualNodeMapper, never()).markRestored(any(), any(), any(), any());
        verify(operationSnapshotMapper, never()).markBatchRolledBack(any(), any());
    }

    /**
     * 验证 MOVE 与 SOFT_DELETE 回滚遇到未锁定但库中仍为 {@code ACTIVE} 的祖先目录时抛出 {@code 409}；
     * 库中确认已非活跃目录时仍正常回退根目录
     */
    @Test
    void shouldRejectUnlockedActiveAncestorWithConflictInMoveAndSoftDeleteRollback() {
        OperationSnapshot mv = snap(70L, "b-mv-race", OperationType.MOVE, 5L, SnapshotStatus.COMMITTED,
            state(VirtualNodeType.FILE, 10L, "f.txt"),
            state(VirtualNodeType.FILE, 2L, "f.txt"));
        VirtualNode curParent = node(2L, 0L, VirtualNodeType.DIR, "cur", "/cur", VirtualNodeStatus.ACTIVE);
        VirtualNode moving = node(5L, 2L, VirtualNodeType.FILE, "f.txt", "/cur/f.txt", VirtualNodeStatus.ACTIVE);
        VirtualNode origParent = node(10L, 20L, VirtualNodeType.DIR, "orig", "/archive/orig", VirtualNodeStatus.ACTIVE);
        VirtualNode liveGrand = node(20L, 0L, VirtualNodeType.DIR, "archive", "/archive", VirtualNodeStatus.ACTIVE);

        when(operationSnapshotMapper.selectByBatchIdForUpdate("b-mv-race")).thenReturn(List.of(mv));
        when(virtualNodeMapper.selectSubtreeAndAncestorsForUpdate(anyCollection(), anyCollection()))
            .thenReturn(List.of(curParent, moving, origParent));
        when(operationSnapshotMapper.selectLatestCommittedSnapshotIds(anyCollection())).thenReturn(List.of(latest(5L, 70L)));
        when(virtualNodeMapper.selectById(20L)).thenReturn(liveGrand);

        assertThatThrownBy(() -> service.rollbackBatch("b-mv-race"))
            .isInstanceOf(BusinessException.class)
            .extracting("errorCode").isEqualTo(ErrorCode.CONFLICT);
        verify(virtualNodeMapper, never()).updateLocationAndPath(any(), any(), any(), any(), any());

        OperationSnapshot del = snap(71L, "b-del-race", OperationType.SOFT_DELETE, 6L, SnapshotStatus.COMMITTED,
            state(VirtualNodeType.FILE, 30L, "g.txt"),
            new NodeStateSnapshot(VirtualNodeType.FILE, 0L, "g.txt", "/old/g.txt", VirtualNodeStatus.RECYCLED, 30L, Instant.now()));
        VirtualNode delNode = node(6L, 0L, VirtualNodeType.FILE, "g.txt", "/old/g.txt", VirtualNodeStatus.RECYCLED);
        VirtualNode liveParent = node(30L, 0L, VirtualNodeType.DIR, "old", "/old", VirtualNodeStatus.ACTIVE);
        when(operationSnapshotMapper.selectByBatchIdForUpdate("b-del-race")).thenReturn(List.of(del));
        when(virtualNodeMapper.selectRecycledSubtreesForUpdate(anyCollection(), isNull())).thenReturn(List.of(delNode));
        when(operationSnapshotMapper.selectLatestCommittedSnapshotIds(anyCollection())).thenReturn(List.of(latest(6L, 71L)));
        when(virtualNodeMapper.selectById(30L)).thenReturn(liveParent);

        assertThatThrownBy(() -> service.rollbackBatch("b-del-race"))
            .isInstanceOf(BusinessException.class)
            .extracting("errorCode").isEqualTo(ErrorCode.CONFLICT);
        verify(virtualNodeMapper, never()).markRestored(any(), any(), any(), any());

        VirtualNode recycledParent = node(30L, 0L, VirtualNodeType.DIR, "old", "/old", VirtualNodeStatus.RECYCLED);
        when(virtualNodeMapper.selectById(30L)).thenReturn(recycledParent);
        when(virtualNodeMapper.selectActiveByParentIdAndName(0L, "g.txt")).thenReturn(null);
        when(virtualNodeMapper.markRestored(eq(6L), eq(0L), eq("/g.txt"), any(Instant.class))).thenReturn(1);
        when(operationSnapshotMapper.markBatchRolledBack(eq("b-del-race"), any(Instant.class))).thenReturn(1);

        SnapshotRollbackResponse fallback = service.rollbackBatch("b-del-race");
        assertThat(fallback.fallbackToRootCount()).isEqualTo(1);
    }

    private OperationSnapshot snap(
        Long id, String batchId, OperationType op, Long nodeId, SnapshotStatus status,
        NodeStateSnapshot before, NodeStateSnapshot after
    ) {
        OperationSnapshot s = new OperationSnapshot();
        s.setId(id);
        s.setBatchId(batchId);
        s.setOpType(op);
        s.setTargetNodeId(nodeId);
        s.setStatus(status);
        s.setBeforeState(before);
        s.setAfterState(after);
        return s;
    }

    private NodeStateSnapshot state(VirtualNodeType type, Long parentId, String name) {
        return new NodeStateSnapshot(type, parentId, name, "/" + name, VirtualNodeStatus.ACTIVE, null, null);
    }

    private VirtualNode node(Long id, Long parentId, VirtualNodeType type, String name, String path, VirtualNodeStatus status) {
        VirtualNode n = new VirtualNode();
        n.setId(id);
        n.setParentId(parentId);
        n.setNodeType(type);
        n.setName(name);
        n.setLogicalPath(path);
        n.setStatus(status);
        return n;
    }

    private NodeLatestSnapshotProjection latest(Long nodeId, Long snapshotId) {
        NodeLatestSnapshotProjection p = new NodeLatestSnapshotProjection();
        p.setTargetNodeId(nodeId);
        p.setLatestSnapshotId(snapshotId);
        return p;
    }
}
