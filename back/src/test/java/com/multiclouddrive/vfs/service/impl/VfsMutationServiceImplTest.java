package com.multiclouddrive.vfs.service.impl;

import com.multiclouddrive.common.api.ErrorCode;
import com.multiclouddrive.common.exception.BusinessException;
import com.multiclouddrive.snapshot.model.NodeStateSnapshot;
import com.multiclouddrive.snapshot.model.OperationType;
import com.multiclouddrive.snapshot.service.OperationSnapshotRecorder;
import com.multiclouddrive.snapshot.service.OperationSnapshotRecorder.NodeChange;
import com.multiclouddrive.storage.model.HealthStatus;
import com.multiclouddrive.storage.model.StorageType;
import com.multiclouddrive.vfs.dto.VfsMoveRequest;
import com.multiclouddrive.vfs.dto.VfsMutationResponse;
import com.multiclouddrive.vfs.dto.VfsRenameRequest;
import com.multiclouddrive.vfs.entity.VirtualNode;
import com.multiclouddrive.vfs.mapper.VirtualNodeMapper;
import com.multiclouddrive.vfs.model.VfsNodeProjection;
import com.multiclouddrive.vfs.model.VirtualNodeStatus;
import com.multiclouddrive.vfs.model.VirtualNodeType;
import com.multiclouddrive.vfs.support.VfsPathSupport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;

import java.sql.SQLException;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link VfsMutationServiceImpl} 单元测试
 */
@ExtendWith(MockitoExtension.class)
class VfsMutationServiceImplTest {

    /**
     * 测试基准时间戳
     */
    private static final Instant BASE_TIME = Instant.parse("2026-12-28T12:00:00Z");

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
     * 被测虚拟节点变更服务
     */
    @InjectMocks
    private VfsMutationServiceImpl vfsMutationService;

    /**
     * 验证目录重命名级联更新 2 层活跃后代逻辑路径并写入 {@code RENAME} 快照
     */
    @Test
    void shouldRenameDirectoryCascadeDescendantsAndRecordSnapshot() {
        VirtualNode root = dirNode(1L, 0L, "docs", "/docs");
        VirtualNode sub = dirNode(2L, 1L, "2026", "/docs/2026");
        VirtualNode leaf = fileNode(3L, 2L, "plan.md", "/docs/2026/plan.md");

        when(virtualNodeMapper.selectSubtreeAndAncestorsForUpdate(List.of(1L), List.of(1L)))
            .thenReturn(List.of(root, sub, leaf));
        when(virtualNodeMapper.selectActiveDescendantIds(List.of(1L))).thenReturn(List.of(2L, 3L));
        when(virtualNodeMapper.selectActiveByParentIdAndName(0L, "archive")).thenReturn(null);
        when(virtualNodeMapper.updateLocationAndPath(eq(1L), eq(0L), eq("archive"), eq("/archive"), any(Instant.class)))
            .thenReturn(1);
        when(virtualNodeMapper.updateLogicalPath(eq(2L), eq("/archive/2026"), any(Instant.class))).thenReturn(1);
        when(virtualNodeMapper.updateLogicalPath(eq(3L), eq("/archive/2026/plan.md"), any(Instant.class))).thenReturn(1);
        when(operationSnapshotRecorder.recordSingle(
            eq(OperationType.RENAME), eq(1L), any(NodeStateSnapshot.class), any(NodeStateSnapshot.class)
        )).thenReturn("batch-rename-1");

        VfsMutationResponse response = vfsMutationService.renameNode(new VfsRenameRequest(1L, "  archive  "));

        assertThat(response.batchId()).isEqualTo("batch-rename-1");
        assertThat(response.affectedCount()).isEqualTo(1);
        assertThat(response.cascadedDescendantCount()).isEqualTo(2);
        assertThat(response.affectedNodes().getFirst().logicalPath()).isEqualTo("/archive");

        ArgumentCaptor<NodeStateSnapshot> beforeCaptor = ArgumentCaptor.forClass(NodeStateSnapshot.class);
        ArgumentCaptor<NodeStateSnapshot> afterCaptor = ArgumentCaptor.forClass(NodeStateSnapshot.class);
        verify(operationSnapshotRecorder).recordSingle(
            eq(OperationType.RENAME), eq(1L), beforeCaptor.capture(), afterCaptor.capture()
        );
        assertThat(beforeCaptor.getValue().logicalPath()).isEqualTo("/docs");
        assertThat(afterCaptor.getValue().name()).isEqualTo("archive");
        assertThat(afterCaptor.getValue().logicalPath()).isEqualTo("/archive");
    }

    /**
     * 验证文件重命名保留存储源脱敏元信息，且同名无变化、重名与并发冲突准确拦截
     */
    @Test
    void shouldRenameFileWithMetaAndHandleConflictsAndValidation() {
        VirtualNode file = fileNode(10L, 0L, "old.pdf", "/old.pdf");
        when(virtualNodeMapper.selectSubtreeAndAncestorsForUpdate(List.of(10L), List.of(10L)))
            .thenReturn(List.of(file));
        when(virtualNodeMapper.selectActiveByParentIdAndName(0L, "new.pdf")).thenReturn(null);
        when(virtualNodeMapper.updateLocationAndPath(eq(10L), eq(0L), eq("new.pdf"), eq("/new.pdf"), any(Instant.class)))
            .thenReturn(1);
        when(operationSnapshotRecorder.recordSingle(
            eq(OperationType.RENAME), eq(10L), any(NodeStateSnapshot.class), any(NodeStateSnapshot.class)
        )).thenReturn("batch-file-1");
        VfsNodeProjection projection = new VfsNodeProjection();
        projection.setId(10L);
        projection.setParentId(0L);
        projection.setNodeType(VirtualNodeType.FILE);
        projection.setName("new.pdf");
        projection.setLogicalPath("/new.pdf");
        projection.setFileSize(2048L);
        projection.setMimeType("application/pdf");
        projection.setStorageSourceId(7L);
        projection.setStorageSourceName("MinIO测试桶");
        projection.setStorageSourceType(StorageType.S3);
        projection.setStorageHealthStatus(HealthStatus.ONLINE);
        when(virtualNodeMapper.selectActiveNodeWithMetaById(10L)).thenReturn(projection);

        VfsMutationResponse ok = vfsMutationService.renameNode(new VfsRenameRequest(10L, "new.pdf"));
        assertThat(ok.affectedNodes().getFirst().storageSourceName()).isEqualTo("MinIO测试桶");
        assertThat(ok.affectedNodes().getFirst().fileSize()).isEqualTo(2048L);

        assertThatThrownBy(() -> vfsMutationService.renameNode(new VfsRenameRequest(10L, "old.pdf")))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(ErrorCode.BAD_REQUEST);

        when(virtualNodeMapper.selectActiveByParentIdAndName(0L, "dup.pdf")).thenReturn(fileNode(11L, 0L, "dup.pdf", "/dup.pdf"));
        assertThatThrownBy(() -> vfsMutationService.renameNode(new VfsRenameRequest(10L, "dup.pdf")))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(ErrorCode.CONFLICT);

        when(virtualNodeMapper.selectActiveByParentIdAndName(0L, "race.pdf")).thenReturn(null);
        when(virtualNodeMapper.updateLocationAndPath(eq(10L), eq(0L), eq("race.pdf"), eq("/race.pdf"), any(Instant.class)))
            .thenThrow(new DataIntegrityViolationException("unique", new SQLException("dup", "23505")));
        assertThatThrownBy(() -> vfsMutationService.renameNode(new VfsRenameRequest(10L, "race.pdf")))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(ErrorCode.CONFLICT);
    }

    /**
     * 验证重命名场景下祖先链断裂、并发新增后代以及后代路径超 2048 字符均在写库前拦截
     */
    @Test
    void shouldRejectRenameOnBrokenChainConcurrentChildAndOverlongDescendantPath() {
        VirtualNode orphan = dirNode(20L, 99L, "orphan", "/missing/orphan");
        when(virtualNodeMapper.selectSubtreeAndAncestorsForUpdate(List.of(20L), List.of(20L)))
            .thenReturn(List.of(orphan));
        assertThatThrownBy(() -> vfsMutationService.renameNode(new VfsRenameRequest(20L, "new-name")))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(ErrorCode.NOT_FOUND);

        VirtualNode dir = dirNode(21L, 0L, "dir", "/dir");
        when(virtualNodeMapper.selectSubtreeAndAncestorsForUpdate(List.of(21L), List.of(21L)))
            .thenReturn(List.of(dir));
        when(virtualNodeMapper.selectActiveDescendantIds(List.of(21L))).thenReturn(List.of(22L));
        assertThatThrownBy(() -> vfsMutationService.renameNode(new VfsRenameRequest(21L, "dir2")))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(ErrorCode.CONFLICT);

        String longChildName = "c".repeat(200);
        VirtualNode base = dirNode(30L, 0L, "a", "/a");
        VirtualNode deepChild = dirNode(31L, 30L, "d1", "/a/d1");
        VirtualNode deepest = fileNode(32L, 31L, longChildName, "/a/d1/" + longChildName);
        StringBuilder path = new StringBuilder("/a/d1");
        List<VirtualNode> chain = new java.util.ArrayList<>(List.of(base, deepChild));
        long prevId = 31L;
        for (int i = 0; i < 8; i++) {
            long nextId = 40L + i;
            String seg = "s".repeat(200);
            path.append('/').append(seg);
            chain.add(dirNode(nextId, prevId, seg, path.toString()));
            prevId = nextId;
        }
        deepest.setParentId(prevId);
        deepest.setLogicalPath(path + "/" + longChildName);
        chain.add(deepest);

        List<Long> chainDescIds = chain.stream().map(VirtualNode::getId).filter(id -> id != 30L).toList();
        when(virtualNodeMapper.selectSubtreeAndAncestorsForUpdate(List.of(30L), List.of(30L))).thenReturn(chain);
        when(virtualNodeMapper.selectActiveDescendantIds(List.of(30L))).thenReturn(chainDescIds);
        when(virtualNodeMapper.selectActiveByParentIdAndName(eq(0L), any())).thenReturn(null);

        String newLongRoot = "r".repeat(VfsPathSupport.MAX_NODE_NAME_LENGTH);
        assertThatThrownBy(() -> vfsMutationService.renameNode(new VfsRenameRequest(30L, newLongRoot)))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(ErrorCode.BAD_REQUEST);
        verify(virtualNodeMapper, never()).updateLocationAndPath(any(), any(), any(), any(), any());
    }

    /**
     * 验证跨目录批量移动（目录级联 + 跳过已在目标目录下的节点）并写入单批次 {@code MOVE} 快照
     */
    @Test
    void shouldMoveMultipleNodesCascadeSubtreeAndSkipAlreadyLocatedItems() {
        VirtualNode target = dirNode(100L, 0L, "target", "/target");
        VirtualNode movingDir = dirNode(1L, 0L, "src", "/src");
        VirtualNode child = fileNode(2L, 1L, "a.txt", "/src/a.txt");
        VirtualNode alreadyInTarget = fileNode(3L, 100L, "stay.txt", "/target/stay.txt");

        when(virtualNodeMapper.selectSubtreeAndAncestorsForUpdate(anyCollection(), anyCollection()))
            .thenReturn(List.of(target, movingDir, child, alreadyInTarget));
        when(virtualNodeMapper.selectActiveDescendantIds(List.of(1L))).thenReturn(List.of(2L));
        when(virtualNodeMapper.selectActiveNamesByParentId(100L)).thenReturn(List.of("stay.txt"));
        when(virtualNodeMapper.updateLocationAndPath(eq(1L), eq(100L), eq("src"), eq("/target/src"), any(Instant.class)))
            .thenReturn(1);
        when(virtualNodeMapper.updateLogicalPath(eq(2L), eq("/target/src/a.txt"), any(Instant.class))).thenReturn(1);
        when(operationSnapshotRecorder.recordBatch(eq(OperationType.MOVE), any())).thenReturn("batch-move-1");

        VfsMutationResponse response = vfsMutationService.moveNodes(new VfsMoveRequest(List.of(1L, 3L, 1L), 100L));

        assertThat(response.batchId()).isEqualTo("batch-move-1");
        assertThat(response.affectedCount()).isEqualTo(1);
        assertThat(response.cascadedDescendantCount()).isEqualTo(1);
        assertThat(response.affectedNodes().getFirst().logicalPath()).isEqualTo("/target/src");

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<NodeChange>> changesCaptor = ArgumentCaptor.forClass(List.class);
        verify(operationSnapshotRecorder).recordBatch(eq(OperationType.MOVE), changesCaptor.capture());
        assertThat(changesCaptor.getValue()).hasSize(1);
        assertThat(changesCaptor.getValue().getFirst().targetNodeId()).isEqualTo(1L);
        assertThat(changesCaptor.getValue().getFirst().afterState().parentId()).isEqualTo(100L);
    }

    /**
     * 验证防成环、同批包含父子、全部无变化、批内重名及目标重名冲突均被拦截
     */
    @Test
    void shouldPreventCyclesAncestorChildOverlapAndNameConflictsOnMove() {
        VirtualNode rootDir = dirNode(1L, 0L, "p", "/p");
        VirtualNode childDir = dirNode(2L, 1L, "c", "/p/c");
        VirtualNode fileA = fileNode(3L, 1L, "dup.txt", "/p/dup.txt");
        VirtualNode otherDir = dirNode(4L, 0L, "other", "/other");
        VirtualNode fileB = fileNode(5L, 4L, "dup.txt", "/other/dup.txt");
        VirtualNode target = dirNode(6L, 0L, "dest", "/dest");

        when(virtualNodeMapper.selectSubtreeAndAncestorsForUpdate(anyCollection(), anyCollection()))
            .thenReturn(List.of(rootDir, childDir, fileA, otherDir, fileB, target));

        assertThatThrownBy(() -> vfsMutationService.moveNodes(new VfsMoveRequest(List.of(1L), 1L)))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(ErrorCode.BAD_REQUEST);

        assertThatThrownBy(() -> vfsMutationService.moveNodes(new VfsMoveRequest(List.of(1L), 2L)))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(ErrorCode.BAD_REQUEST);

        assertThatThrownBy(() -> vfsMutationService.moveNodes(new VfsMoveRequest(List.of(1L, 2L), 6L)))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(ErrorCode.BAD_REQUEST);

        assertThatThrownBy(() -> vfsMutationService.moveNodes(new VfsMoveRequest(List.of(2L), 1L)))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(ErrorCode.BAD_REQUEST);

        assertThatThrownBy(() -> vfsMutationService.moveNodes(new VfsMoveRequest(List.of(3L, 5L), 6L)))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(ErrorCode.CONFLICT);

        when(virtualNodeMapper.selectActiveNamesByParentId(6L)).thenReturn(List.of("dup.txt"));
        assertThatThrownBy(() -> vfsMutationService.moveNodes(new VfsMoveRequest(List.of(3L), 6L)))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(ErrorCode.CONFLICT);

        assertThatThrownBy(() -> vfsMutationService.moveNodes(new VfsMoveRequest(List.of(1L), 3L)))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(ErrorCode.BAD_REQUEST);

        verify(virtualNodeMapper, never()).updateLocationAndPath(any(), any(), any(), any(), any());
    }

    private VirtualNode dirNode(Long id, Long parentId, String name, String path) {
        VirtualNode node = new VirtualNode();
        node.setId(id);
        node.setParentId(parentId);
        node.setNodeType(VirtualNodeType.DIR);
        node.setName(name);
        node.setLogicalPath(path);
        node.setStatus(VirtualNodeStatus.ACTIVE);
        node.setCreatedAt(BASE_TIME);
        node.setUpdatedAt(BASE_TIME);
        return node;
    }

    private VirtualNode fileNode(Long id, Long parentId, String name, String path) {
        VirtualNode node = new VirtualNode();
        node.setId(id);
        node.setParentId(parentId);
        node.setNodeType(VirtualNodeType.FILE);
        node.setName(name);
        node.setLogicalPath(path);
        node.setFileObjectId(id + 1000L);
        node.setStatus(VirtualNodeStatus.ACTIVE);
        node.setCreatedAt(BASE_TIME);
        node.setUpdatedAt(BASE_TIME);
        return node;
    }
}
