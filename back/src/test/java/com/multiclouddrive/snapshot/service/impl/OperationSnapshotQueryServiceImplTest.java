package com.multiclouddrive.snapshot.service.impl;

import com.multiclouddrive.common.api.ErrorCode;
import com.multiclouddrive.common.exception.BusinessException;
import com.multiclouddrive.snapshot.dto.SnapshotBatchDetailResponse;
import com.multiclouddrive.snapshot.dto.SnapshotBatchPageResponse;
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
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link OperationSnapshotQueryServiceImpl} 单元测试
 */
@ExtendWith(MockitoExtension.class)
class OperationSnapshotQueryServiceImplTest {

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
     * 待测查询服务实现
     */
    @InjectMocks
    private OperationSnapshotQueryServiceImpl service;

    /**
     * 验证分页默认值、非法边界校验、空结果短路与通配符转义
     */
    @Test
    void shouldValidatePaginationShortCircuitAndEscapeKeyword() {
        assertThatThrownBy(() -> service.listBatches(null, null, null, 0, 20))
            .isInstanceOf(BusinessException.class)
            .extracting("errorCode").isEqualTo(ErrorCode.BAD_REQUEST);
        assertThatThrownBy(() -> service.listBatches(null, null, null, 1, 0))
            .isInstanceOf(BusinessException.class)
            .extracting("errorCode").isEqualTo(ErrorCode.BAD_REQUEST);
        assertThatThrownBy(() -> service.listBatches(null, null, null, 1, 101))
            .isInstanceOf(BusinessException.class)
            .extracting("errorCode").isEqualTo(ErrorCode.BAD_REQUEST);

        when(operationSnapshotMapper.countBatches(null, null, "%a\\\\b\\%c\\_d%")).thenReturn(0L);
        SnapshotBatchPageResponse empty = service.listBatches(null, null, "  a\\b%c_d  ", null, null);
        assertThat(empty.page()).isEqualTo(1);
        assertThat(empty.pageSize()).isEqualTo(20);
        assertThat(empty.total()).isZero();
        assertThat(empty.items()).isEmpty();
        verify(operationSnapshotMapper, never()).selectBatchIdsPage(null, null, "%a\\\\b\\%c\\_d%", 20, 0L);

        when(operationSnapshotMapper.countBatches("MOVE", "COMMITTED", null)).thenReturn(5L);
        SnapshotBatchPageResponse outOfRange = service.listBatches(OperationType.MOVE, SnapshotStatus.COMMITTED, null, 2, 10);
        assertThat(outOfRange.total()).isEqualTo(5L);
        assertThat(outOfRange.items()).isEmpty();
        verify(operationSnapshotMapper, never()).selectBatchIdsPage("MOVE", "COMMITTED", null, 10, 10L);
    }

    /**
     * 验证全部 5 类操作的单条与多条摘要文案及可回滚 6 分支预判
     */
    @Test
    void shouldBuildSummariesAndEvaluateAllRollbackableBranches() {
        Instant now = Instant.parse("2026-12-29T10:00:00Z");
        VirtualNode activeFile = node(1L, VirtualNodeType.FILE, 2L, "new.pdf", "/renamed-parent/new.pdf", VirtualNodeStatus.ACTIVE);
        VirtualNode activeDir = node(2L, VirtualNodeType.DIR, 0L, "docs", "/docs", VirtualNodeStatus.ACTIVE);
        VirtualNode purged = node(3L, VirtualNodeType.FILE, 0L, "gone.txt", "/gone.txt", VirtualNodeStatus.PURGED);
        VirtualNode mismatch = node(4L, VirtualNodeType.FILE, 9L, "diff.txt", "/other/diff.txt", VirtualNodeStatus.ACTIVE);

        OperationSnapshot sRename = snap(10L, "b-ren", OperationType.RENAME, 1L, SnapshotStatus.COMMITTED, now,
            state(VirtualNodeType.FILE, 2L, "old.pdf", "/p/old.pdf", VirtualNodeStatus.ACTIVE),
            state(VirtualNodeType.FILE, 2L, "new.pdf", "/p/new.pdf", VirtualNodeStatus.ACTIVE));
        OperationSnapshot sMove = snap(11L, "b-mov", OperationType.MOVE, 1L, SnapshotStatus.COMMITTED, now,
            state(VirtualNodeType.FILE, 0L, "new.pdf", "/new.pdf", VirtualNodeStatus.ACTIVE),
            state(VirtualNodeType.FILE, 2L, "new.pdf", "/p/new.pdf", VirtualNodeStatus.ACTIVE));
        OperationSnapshot sRolled = snap(12L, "b-rb", OperationType.SOFT_DELETE, 1L, SnapshotStatus.ROLLED_BACK, now,
            state(VirtualNodeType.FILE, 2L, "new.pdf", "/p/new.pdf", VirtualNodeStatus.ACTIVE),
            state(VirtualNodeType.FILE, 0L, "new.pdf", "/p/new.pdf", VirtualNodeStatus.RECYCLED));
        OperationSnapshot sPurged = snap(13L, "b-prg", OperationType.DEDUP_CLEAN, 3L, SnapshotStatus.COMMITTED, now,
            state(VirtualNodeType.FILE, 0L, "gone.txt", "/gone.txt", VirtualNodeStatus.ACTIVE),
            state(VirtualNodeType.FILE, 0L, "gone.txt", "/gone.txt", VirtualNodeStatus.RECYCLED));
        OperationSnapshot sMismatch = snap(14L, "b-mis", OperationType.SOFT_DELETE, 4L, SnapshotStatus.COMMITTED, now,
            state(VirtualNodeType.FILE, 0L, "diff.txt", "/diff.txt", VirtualNodeStatus.ACTIVE),
            state(VirtualNodeType.FILE, 0L, "diff.txt", "/diff.txt", VirtualNodeStatus.RECYCLED));
        OperationSnapshot sRestore1 = snap(15L, "b-rst", OperationType.RESTORE, 2L, SnapshotStatus.COMMITTED, now,
            state(VirtualNodeType.DIR, 0L, "docs", "/docs", VirtualNodeStatus.RECYCLED),
            state(VirtualNodeType.DIR, 0L, "docs", "/docs", VirtualNodeStatus.ACTIVE));
        OperationSnapshot sRestore2 = snap(16L, "b-rst", OperationType.RESTORE, 1L, SnapshotStatus.COMMITTED, now,
            state(VirtualNodeType.FILE, 0L, "new.pdf", "/p/new.pdf", VirtualNodeStatus.RECYCLED),
            state(VirtualNodeType.FILE, 2L, "new.pdf", "/p/new.pdf", VirtualNodeStatus.ACTIVE));

        List<String> ids = List.of("b-ren", "b-mov", "b-rb", "b-prg", "b-mis", "b-rst");
        when(operationSnapshotMapper.countBatches(null, null, null)).thenReturn(6L);
        when(operationSnapshotMapper.selectBatchIdsPage(null, null, null, 20, 0L)).thenReturn(ids);
        when(operationSnapshotMapper.selectByBatchIds(ids)).thenReturn(List.of(sRename, sMove, sRolled, sPurged, sMismatch, sRestore1, sRestore2));
        when(virtualNodeMapper.selectByIds(anyCollection())).thenReturn(List.of(activeFile, activeDir, purged, mismatch));
        when(operationSnapshotMapper.selectLatestCommittedSnapshotIds(anyCollection()))
            .thenReturn(List.of(latest(1L, 16L), latest(2L, 15L), latest(3L, 13L), latest(4L, 14L)));
        when(operationSnapshotMapper.selectRestoreSnapshotIdsWithNewerChildren(List.of(15L))).thenReturn(List.of(15L));

        SnapshotBatchPageResponse page = service.listBatches(null, null, null, 1, 20);
        assertThat(page.items()).hasSize(6);
        assertThat(page.items().get(0).summary()).isEqualTo("old.pdf → new.pdf");
        assertThat(page.items().get(0).rollbackable()).isFalse();
        assertThat(page.items().get(0).nonRollbackReason()).contains("更新的已提交操作");
        assertThat(page.items().get(1).summary()).isEqualTo("/new.pdf → /p/new.pdf");
        assertThat(page.items().get(2).summary()).isEqualTo("移入回收站：/p/new.pdf");
        assertThat(page.items().get(2).nonRollbackReason()).isEqualTo("该操作批次已回滚");
        assertThat(page.items().get(3).summary()).isEqualTo("查重清理：/gone.txt");
        assertThat(page.items().get(3).nonRollbackReason()).contains("已彻底销毁");
        assertThat(page.items().get(4).nonRollbackReason()).contains("不一致");
        assertThat(page.items().get(5).summary()).isEqualTo("docs 等 2 项还原");
        assertThat(page.items().get(5).nonRollbackReason()).contains("活跃子节点");
    }

    /**
     * 验证仅父目录更名引起 {@code logicalPath} 变化不误拦回滚、非目录 RESTORE 不查子节点、以及详情 200/404
     */
    @Test
    void shouldAllowLogicalPathOnlyDriftAndHandleBatchDetail() {
        Instant now = Instant.parse("2026-12-29T10:00:00Z");
        OperationSnapshot sFileRestore = snap(20L, "b-ok", OperationType.RESTORE, 5L, SnapshotStatus.COMMITTED, now,
            state(VirtualNodeType.FILE, 0L, "a.txt", "/old/a.txt", VirtualNodeStatus.RECYCLED),
            state(VirtualNodeType.FILE, 9L, "a.txt", "/old/a.txt", VirtualNodeStatus.ACTIVE));
        VirtualNode current = node(5L, VirtualNodeType.FILE, 9L, "a.txt", "/renamed/a.txt", VirtualNodeStatus.ACTIVE);

        when(operationSnapshotMapper.selectByBatchId("b-ok")).thenReturn(List.of(sFileRestore));
        when(virtualNodeMapper.selectByIds(anyCollection())).thenReturn(List.of(current));
        when(operationSnapshotMapper.selectLatestCommittedSnapshotIds(anyCollection())).thenReturn(List.of(latest(5L, 20L)));

        SnapshotBatchDetailResponse detail = service.getBatchDetail(" b-ok ");
        assertThat(detail.rollbackable()).isTrue();
        assertThat(detail.nonRollbackReason()).isNull();
        assertThat(detail.summary()).isEqualTo("还原至 /old/a.txt");
        assertThat(detail.items().get(0).currentState().exists()).isTrue();
        assertThat(detail.items().get(0).currentState().logicalPath()).isEqualTo("/renamed/a.txt");
        verify(operationSnapshotMapper, never()).selectRestoreSnapshotIdsWithNewerChildren(anyCollection());

        when(operationSnapshotMapper.selectByBatchId("missing")).thenReturn(List.of());
        assertThatThrownBy(() -> service.getBatchDetail("  "))
            .isInstanceOf(BusinessException.class).extracting("errorCode").isEqualTo(ErrorCode.NOT_FOUND);
        assertThatThrownBy(() -> service.getBatchDetail("missing"))
            .isInstanceOf(BusinessException.class).extracting("errorCode").isEqualTo(ErrorCode.NOT_FOUND);
    }

    /**
     * 验证回滚预判拦截目标目录重名冲突（含失效父目录回退根目录）与 {@code MOVE} 成环（含同批次移动子树）
     */
    @Test
    void shouldPredictNameConflictAndMoveCycleAsNonRollbackable() {
        Instant now = Instant.parse("2026-12-29T10:00:00Z");

        OperationSnapshot renConflict = snap(30L, "b-ren-dup", OperationType.RENAME, 1L, SnapshotStatus.COMMITTED, now,
            state(VirtualNodeType.FILE, 10L, "orig.txt", "/p/orig.txt", VirtualNodeStatus.ACTIVE),
            state(VirtualNodeType.FILE, 10L, "curr.txt", "/p/curr.txt", VirtualNodeStatus.ACTIVE));
        VirtualNode renNode = node(1L, VirtualNodeType.FILE, 10L, "curr.txt", "/p/curr.txt", VirtualNodeStatus.ACTIVE);
        VirtualNode dupInParent = node(99L, VirtualNodeType.FILE, 10L, "orig.txt", "/p/orig.txt", VirtualNodeStatus.ACTIVE);

        when(operationSnapshotMapper.selectByBatchId("b-ren-dup")).thenReturn(List.of(renConflict));
        when(virtualNodeMapper.selectByIds(anyCollection())).thenReturn(List.of(renNode));
        when(operationSnapshotMapper.selectLatestCommittedSnapshotIds(anyCollection())).thenReturn(List.of(latest(1L, 30L)));
        when(virtualNodeMapper.selectActiveIdParentNameByParentIds(anyCollection())).thenReturn(List.of(dupInParent));

        SnapshotBatchDetailResponse renDetail = service.getBatchDetail("b-ren-dup");
        assertThat(renDetail.rollbackable()).isFalse();
        assertThat(renDetail.nonRollbackReason()).contains("同名");

        // SOFT_DELETE 原父目录失效回退根目录且根目录存在同名节点
        OperationSnapshot delFallback = snap(31L, "b-del-dup", OperationType.SOFT_DELETE, 2L, SnapshotStatus.COMMITTED, now,
            state(VirtualNodeType.FILE, 88L, "lost.txt", "/gone/lost.txt", VirtualNodeStatus.ACTIVE),
            state(VirtualNodeType.FILE, 0L, "lost.txt", "/gone/lost.txt", VirtualNodeStatus.RECYCLED));
        VirtualNode delNode = node(2L, VirtualNodeType.FILE, 0L, "lost.txt", "/gone/lost.txt", VirtualNodeStatus.RECYCLED);
        VirtualNode goneParent = node(88L, VirtualNodeType.DIR, 0L, "gone", "/gone", VirtualNodeStatus.RECYCLED);
        VirtualNode rootDup = node(100L, VirtualNodeType.FILE, 0L, "lost.txt", "/lost.txt", VirtualNodeStatus.ACTIVE);

        when(operationSnapshotMapper.selectByBatchId("b-del-dup")).thenReturn(List.of(delFallback));
        when(virtualNodeMapper.selectByIds(anyCollection())).thenAnswer(inv -> {
            java.util.Collection<Long> req = inv.getArgument(0);
            if (req.contains(2L)) {
                return List.of(delNode);
            }
            return List.of(goneParent);
        });
        when(operationSnapshotMapper.selectLatestCommittedSnapshotIds(anyCollection())).thenReturn(List.of(latest(2L, 31L)));
        when(virtualNodeMapper.selectActiveIdParentNameByParentIds(anyCollection())).thenReturn(List.of(rootDup));

        SnapshotBatchDetailResponse delDetail = service.getBatchDetail("b-del-dup");
        assertThat(delDetail.rollbackable()).isFalse();
        assertThat(delDetail.nonRollbackReason()).contains("同名");

        // MOVE 回滚目标父目录位于自身子孙目录下 -> 拦截循环引用
        OperationSnapshot moveSelfCycle = snap(32L, "b-mv-cyc", OperationType.MOVE, 5L, SnapshotStatus.COMMITTED, now,
            state(VirtualNodeType.DIR, 6L, "dirA", "/dirB/dirA", VirtualNodeStatus.ACTIVE),
            state(VirtualNodeType.DIR, 0L, "dirA", "/dirA", VirtualNodeStatus.ACTIVE));
        VirtualNode dirA = node(5L, VirtualNodeType.DIR, 0L, "dirA", "/dirA", VirtualNodeStatus.ACTIVE);
        VirtualNode dirB = node(6L, VirtualNodeType.DIR, 5L, "dirB", "/dirA/dirB", VirtualNodeStatus.ACTIVE);

        when(operationSnapshotMapper.selectByBatchId("b-mv-cyc")).thenReturn(List.of(moveSelfCycle));
        when(virtualNodeMapper.selectByIds(anyCollection())).thenAnswer(inv -> {
            java.util.Collection<Long> req = inv.getArgument(0);
            if (req.contains(5L)) {
                return List.of(dirA);
            }
            return List.of(dirB);
        });
        when(operationSnapshotMapper.selectLatestCommittedSnapshotIds(anyCollection())).thenReturn(List.of(latest(5L, 32L)));

        SnapshotBatchDetailResponse cycDetail = service.getBatchDetail("b-mv-cyc");
        assertThat(cycDetail.rollbackable()).isFalse();
        assertThat(cycDetail.nonRollbackReason()).contains("循环引用");

        // 同批次移动目录：将 dirC 移回 dirD 子树内，且 dirD 也在本批次移动 -> 拦截循环引用
        OperationSnapshot batchMove1 = snap(33L, "b-mv-bc", OperationType.MOVE, 7L, SnapshotStatus.COMMITTED, now,
            state(VirtualNodeType.DIR, 9L, "dirC", "/dirD/sub/dirC", VirtualNodeStatus.ACTIVE),
            state(VirtualNodeType.DIR, 0L, "dirC", "/dirC", VirtualNodeStatus.ACTIVE));
        OperationSnapshot batchMove2 = snap(34L, "b-mv-bc", OperationType.MOVE, 8L, SnapshotStatus.COMMITTED, now,
            state(VirtualNodeType.DIR, 0L, "dirD", "/dirD", VirtualNodeStatus.ACTIVE),
            state(VirtualNodeType.DIR, 0L, "dirD", "/dirD", VirtualNodeStatus.ACTIVE));
        VirtualNode dirC = node(7L, VirtualNodeType.DIR, 0L, "dirC", "/dirC", VirtualNodeStatus.ACTIVE);
        VirtualNode dirD = node(8L, VirtualNodeType.DIR, 0L, "dirD", "/dirD", VirtualNodeStatus.ACTIVE);
        VirtualNode subUnderD = node(9L, VirtualNodeType.DIR, 8L, "sub", "/dirD/sub", VirtualNodeStatus.ACTIVE);

        when(operationSnapshotMapper.selectByBatchId("b-mv-bc")).thenReturn(List.of(batchMove1, batchMove2));
        when(virtualNodeMapper.selectByIds(anyCollection())).thenAnswer(inv -> {
            java.util.Collection<Long> req = inv.getArgument(0);
            if (req.contains(7L)) {
                return List.of(dirC, dirD);
            }
            return List.of(subUnderD);
        });
        when(operationSnapshotMapper.selectLatestCommittedSnapshotIds(anyCollection()))
            .thenReturn(List.of(latest(7L, 33L), latest(8L, 34L)));

        SnapshotBatchDetailResponse batchCycDetail = service.getBatchDetail("b-mv-bc");
        assertThat(batchCycDetail.rollbackable()).isFalse();
        assertThat(batchCycDetail.nonRollbackReason()).contains("循环引用");

        // 无冲突且仅命中自身记录时允许回滚
        OperationSnapshot renOk = snap(35L, "b-ren-ok", OperationType.RENAME, 1L, SnapshotStatus.COMMITTED, now,
            state(VirtualNodeType.FILE, 10L, "orig.txt", "/p/orig.txt", VirtualNodeStatus.ACTIVE),
            state(VirtualNodeType.FILE, 10L, "curr.txt", "/p/curr.txt", VirtualNodeStatus.ACTIVE));
        when(operationSnapshotMapper.selectByBatchId("b-ren-ok")).thenReturn(List.of(renOk));
        when(virtualNodeMapper.selectByIds(anyCollection())).thenReturn(List.of(renNode));
        when(operationSnapshotMapper.selectLatestCommittedSnapshotIds(anyCollection())).thenReturn(List.of(latest(1L, 35L)));
        when(virtualNodeMapper.selectActiveIdParentNameByParentIds(anyCollection()))
            .thenReturn(List.of(node(1L, VirtualNodeType.FILE, 10L, "orig.txt", "/p/orig.txt", VirtualNodeStatus.ACTIVE)));

        SnapshotBatchDetailResponse okDetail = service.getBatchDetail("b-ren-ok");
        assertThat(okDetail.rollbackable()).isTrue();
        assertThat(okDetail.nonRollbackReason()).isNull();
    }

    private OperationSnapshot snap(
        Long id, String batchId, OperationType op, Long nodeId, SnapshotStatus status, Instant time,
        NodeStateSnapshot before, NodeStateSnapshot after
    ) {
        OperationSnapshot s = new OperationSnapshot();
        s.setId(id);
        s.setBatchId(batchId);
        s.setOpType(op);
        s.setTargetNodeId(nodeId);
        s.setStatus(status);
        s.setCreatedAt(time);
        s.setRolledBackAt(status == SnapshotStatus.ROLLED_BACK ? time.plusSeconds(1) : null);
        s.setBeforeState(before);
        s.setAfterState(after);
        return s;
    }

    private NodeStateSnapshot state(VirtualNodeType type, Long parentId, String name, String path, VirtualNodeStatus status) {
        return new NodeStateSnapshot(type, parentId, name, path, status, null, null);
    }

    private VirtualNode node(Long id, VirtualNodeType type, Long parentId, String name, String path, VirtualNodeStatus status) {
        VirtualNode n = new VirtualNode();
        n.setId(id);
        n.setNodeType(type);
        n.setParentId(parentId);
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
