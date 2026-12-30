package com.multiclouddrive.dedup.service.impl;

import com.multiclouddrive.common.api.ErrorCode;
import com.multiclouddrive.common.exception.BusinessException;
import com.multiclouddrive.dedup.dto.DedupCleanRequest;
import com.multiclouddrive.dedup.dto.DedupCleanResponse;
import com.multiclouddrive.dedup.entity.DedupGroup;
import com.multiclouddrive.dedup.entity.DedupGroupItem;
import com.multiclouddrive.dedup.mapper.DedupGroupItemMapper;
import com.multiclouddrive.dedup.mapper.DedupGroupMapper;
import com.multiclouddrive.dedup.model.DedupItemActionStatus;
import com.multiclouddrive.recycle.dto.RecycleSoftDeleteResponse;
import com.multiclouddrive.recycle.service.RecycleSoftDeleteService;
import com.multiclouddrive.snapshot.model.OperationType;
import com.multiclouddrive.vfs.entity.VirtualNode;
import com.multiclouddrive.vfs.mapper.VirtualNodeMapper;
import com.multiclouddrive.vfs.model.VirtualNodeStatus;
import com.multiclouddrive.vfs.model.VirtualNodeType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.stream.LongStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link DedupCleanServiceImpl} 纯单元测试
 */
@ExtendWith(MockitoExtension.class)
class DedupCleanServiceImplTest {

    /**
     * 模拟冗余簇成员表 Mapper
     */
    @Mock
    private DedupGroupItemMapper dedupGroupItemMapper;

    /**
     * 模拟冗余簇表 Mapper
     */
    @Mock
    private DedupGroupMapper dedupGroupMapper;

    /**
     * 模拟虚拟节点表 Mapper
     */
    @Mock
    private VirtualNodeMapper virtualNodeMapper;

    /**
     * 模拟回收站批量软删除服务
     */
    @Mock
    private RecycleSoftDeleteService recycleSoftDeleteService;

    /**
     * 待测清洗服务
     */
    @InjectMocks
    private DedupCleanServiceImpl service;

    /**
     * 验证非法参数、成员缺失与跨任务混选均被拦截
     */
    @Test
    void shouldRejectInvalidMissingAndCrossTaskItems() {
        assertThatThrownBy(() -> service.cleanItems(new DedupCleanRequest(List.of())))
            .isInstanceOf(BusinessException.class).extracting("errorCode").isEqualTo(ErrorCode.BAD_REQUEST);
        assertThatThrownBy(() -> service.cleanItems(new DedupCleanRequest(List.of(0L))))
            .isInstanceOf(BusinessException.class).extracting("errorCode").isEqualTo(ErrorCode.BAD_REQUEST);
        List<Long> overLimit = LongStream.rangeClosed(1L, 201L).boxed().toList();
        assertThatThrownBy(() -> service.cleanItems(new DedupCleanRequest(overLimit)))
            .isInstanceOf(BusinessException.class).extracting("errorCode").isEqualTo(ErrorCode.BAD_REQUEST);

        when(dedupGroupItemMapper.selectByIds(List.of(1L, 2L))).thenReturn(List.of(item(1L, 10L, 100L)));
        assertThatThrownBy(() -> service.cleanItems(new DedupCleanRequest(List.of(1L, 2L))))
            .isInstanceOf(BusinessException.class).extracting("errorCode").isEqualTo(ErrorCode.NOT_FOUND);

        when(dedupGroupItemMapper.selectByIds(List.of(1L, 2L)))
            .thenReturn(List.of(item(1L, 10L, 100L), item(2L, 20L, 200L)));
        when(dedupGroupMapper.selectByIds(any())).thenReturn(List.of(group(10L, 1L, 1000L), group(20L, 2L, 1000L)));
        assertThatThrownBy(() -> service.cleanItems(new DedupCleanRequest(List.of(1L, 2L))))
            .isInstanceOf(BusinessException.class).extracting("errorCode").isEqualTo(ErrorCode.BAD_REQUEST);
        verify(recycleSoftDeleteService, never()).softDeleteNodes(any(), any());
    }

    /**
     * 验证防整组全删与非活跃待清理项均抛 409 且绝不触发软删除
     */
    @Test
    void shouldRejectAllDeleteAndInactiveTargetItems() {
        DedupGroupItem i1 = item(1L, 10L, 101L);
        DedupGroupItem i2 = item(2L, 10L, 102L);
        when(dedupGroupItemMapper.selectByIds(List.of(1L, 2L))).thenReturn(List.of(i1, i2));
        when(dedupGroupMapper.selectByIds(any())).thenReturn(List.of(group(10L, 5L, 1000L)));
        when(dedupGroupItemMapper.selectByGroupIds(any())).thenReturn(List.of(i1, i2));
        when(virtualNodeMapper.selectSubtreeAndAncestorsForUpdate(any(), isNull()))
            .thenReturn(List.of(fileNode(101L, 1001L, VirtualNodeStatus.ACTIVE), fileNode(102L, 1002L, VirtualNodeStatus.ACTIVE)));
        when(dedupGroupItemMapper.selectByGroupIdsForUpdate(any())).thenReturn(List.of(i1, i2));

        assertThatThrownBy(() -> service.cleanItems(new DedupCleanRequest(List.of(1L, 2L))))
            .isInstanceOf(BusinessException.class).extracting("errorCode").isEqualTo(ErrorCode.CONFLICT);

        when(dedupGroupItemMapper.selectByIds(List.of(1L))).thenReturn(List.of(i1));
        when(virtualNodeMapper.selectSubtreeAndAncestorsForUpdate(any(), isNull()))
            .thenReturn(List.of(fileNode(101L, 1001L, VirtualNodeStatus.RECYCLED), fileNode(102L, 1002L, VirtualNodeStatus.ACTIVE)));
        assertThatThrownBy(() -> service.cleanItems(new DedupCleanRequest(List.of(1L))))
            .isInstanceOf(BusinessException.class).extracting("errorCode").isEqualTo(ErrorCode.CONFLICT);
        verify(recycleSoftDeleteService, never()).softDeleteNodes(any(), any());
    }

    /**
     * 验证 3 副本清 1 份保持其余 PENDING、2 副本清 1 份标记幸存者 KEPT 及共享物理对象核算 0 释放
     */
    @Test
    void shouldCleanSafelyAndTrackKeptAndReclaimableBytes() {
        DedupGroupItem a1 = item(1L, 10L, 101L);
        DedupGroupItem a2 = item(2L, 10L, 102L);
        DedupGroupItem a3 = item(3L, 10L, 103L);
        DedupGroupItem b1 = item(4L, 20L, 201L);
        DedupGroupItem b2 = item(5L, 20L, 202L);

        when(dedupGroupItemMapper.selectByIds(List.of(2L, 5L))).thenReturn(List.of(a2, b2));
        when(dedupGroupMapper.selectByIds(any())).thenReturn(List.of(group(10L, 9L, 1000L), group(20L, 9L, 2000L)));
        when(dedupGroupItemMapper.selectByGroupIds(any())).thenReturn(List.of(a1, a2, a3, b1, b2));
        when(virtualNodeMapper.selectSubtreeAndAncestorsForUpdate(any(), isNull())).thenReturn(List.of(
            fileNode(101L, 1001L, VirtualNodeStatus.ACTIVE),
            fileNode(102L, 1002L, VirtualNodeStatus.ACTIVE),
            fileNode(103L, 1003L, VirtualNodeStatus.ACTIVE),
            fileNode(201L, 2001L, VirtualNodeStatus.ACTIVE),
            fileNode(202L, 2001L, VirtualNodeStatus.ACTIVE)
        ));
        when(dedupGroupItemMapper.selectByGroupIdsForUpdate(any())).thenReturn(List.of(a1, a2, a3, b1, b2));
        when(recycleSoftDeleteService.softDeleteNodes(List.of(102L, 202L), OperationType.DEDUP_CLEAN))
            .thenReturn(new RecycleSoftDeleteResponse("batch-1", 2, 0));

        DedupCleanResponse resp = service.cleanItems(new DedupCleanRequest(List.of(2L, 5L)));
        assertThat(resp.taskId()).isEqualTo(9L);
        assertThat(resp.batchId()).isEqualTo("batch-1");
        assertThat(resp.cleanedCount()).isEqualTo(2);
        assertThat(resp.affectedGroupCount()).isEqualTo(2);
        assertThat(resp.estimatedReclaimableBytes()).isEqualTo(1000L);
        verify(dedupGroupItemMapper).updateActionStatusByIds(List.of(2L, 5L), DedupItemActionStatus.CLEANED);
        verify(dedupGroupItemMapper).updateActionStatusByIds(eq(List.of(4L)), eq(DedupItemActionStatus.KEPT));
    }

    /**
     * 验证兄弟节点在等锁期间被并发迁入未锁定活跃父目录时抛 409，避免误标幸存者 KEPT；
     * 以及多活幸存项存在遗留 KEPT 状态时顺带复位为 PENDING
     */
    @Test
    void shouldRejectUnlockedActiveAncestorAndResetStaleSurvivorStatus() {
        DedupGroupItem a1 = item(1L, 10L, 101L);
        DedupGroupItem a2 = item(2L, 10L, 102L);
        DedupGroupItem a3 = item(3L, 10L, 103L);
        a1.setActionStatus(DedupItemActionStatus.KEPT);

        VirtualNode movedSibling = fileNode(101L, 1001L, VirtualNodeStatus.ACTIVE);
        movedSibling.setParentId(900L);
        VirtualNode unlockedDir = new VirtualNode();
        unlockedDir.setId(900L);
        unlockedDir.setParentId(0L);
        unlockedDir.setNodeType(VirtualNodeType.DIR);
        unlockedDir.setStatus(VirtualNodeStatus.ACTIVE);

        when(dedupGroupItemMapper.selectByIds(List.of(2L))).thenReturn(List.of(a2));
        when(dedupGroupMapper.selectByIds(any())).thenReturn(List.of(group(10L, 9L, 1000L)));
        when(dedupGroupItemMapper.selectByGroupIds(any())).thenReturn(List.of(a1, a2, a3));
        when(virtualNodeMapper.selectSubtreeAndAncestorsForUpdate(any(), isNull())).thenReturn(List.of(
            movedSibling, fileNode(102L, 1002L, VirtualNodeStatus.ACTIVE), fileNode(103L, 1003L, VirtualNodeStatus.ACTIVE)
        ));
        when(dedupGroupItemMapper.selectByGroupIdsForUpdate(any())).thenReturn(List.of(a1, a2, a3));
        when(virtualNodeMapper.selectById(900L)).thenReturn(unlockedDir);

        assertThatThrownBy(() -> service.cleanItems(new DedupCleanRequest(List.of(2L))))
            .isInstanceOf(BusinessException.class).extracting("errorCode").isEqualTo(ErrorCode.CONFLICT);
        verify(recycleSoftDeleteService, never()).softDeleteNodes(any(), any());

        movedSibling.setParentId(0L);
        when(recycleSoftDeleteService.softDeleteNodes(List.of(102L), OperationType.DEDUP_CLEAN))
            .thenReturn(new RecycleSoftDeleteResponse("batch-reset", 1, 0));
        service.cleanItems(new DedupCleanRequest(List.of(2L)));
        verify(dedupGroupItemMapper).updateActionStatusByIds(List.of(1L), DedupItemActionStatus.PENDING);
    }

    private DedupGroupItem item(Long id, Long groupId, Long nodeId) {
        DedupGroupItem i = new DedupGroupItem();
        i.setId(id);
        i.setGroupId(groupId);
        i.setVirtualNodeId(nodeId);
        i.setActionStatus(DedupItemActionStatus.PENDING);
        return i;
    }

    private DedupGroup group(Long id, Long taskId, long fileSize) {
        DedupGroup g = new DedupGroup();
        g.setId(id);
        g.setTaskId(taskId);
        g.setFileSize(fileSize);
        return g;
    }

    private VirtualNode fileNode(Long id, Long fileObjectId, VirtualNodeStatus status) {
        VirtualNode n = new VirtualNode();
        n.setId(id);
        n.setParentId(0L);
        n.setNodeType(VirtualNodeType.FILE);
        n.setFileObjectId(fileObjectId);
        n.setStatus(status);
        return n;
    }
}
