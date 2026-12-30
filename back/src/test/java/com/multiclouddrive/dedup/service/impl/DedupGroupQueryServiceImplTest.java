package com.multiclouddrive.dedup.service.impl;

import com.multiclouddrive.common.api.ErrorCode;
import com.multiclouddrive.common.exception.BusinessException;
import com.multiclouddrive.dedup.dto.DedupGroupPageResponse;
import com.multiclouddrive.dedup.entity.DedupTask;
import com.multiclouddrive.dedup.mapper.DedupGroupItemMapper;
import com.multiclouddrive.dedup.mapper.DedupGroupMapper;
import com.multiclouddrive.dedup.mapper.DedupGroupMapper.GroupPageRow;
import com.multiclouddrive.dedup.mapper.DedupGroupMapper.TaskSummaryRow;
import com.multiclouddrive.dedup.mapper.DedupTaskMapper;
import com.multiclouddrive.dedup.model.DedupGroupMemberProjection;
import com.multiclouddrive.dedup.model.DedupItemActionStatus;
import com.multiclouddrive.dedup.model.DedupMatchType;
import com.multiclouddrive.dedup.model.DedupTaskStatus;
import com.multiclouddrive.dedup.service.DedupGroupQueryService.QueryParams;
import com.multiclouddrive.source.entity.StorageSource;
import com.multiclouddrive.source.mapper.StorageSourceMapper;
import com.multiclouddrive.storage.model.HealthStatus;
import com.multiclouddrive.storage.model.StorageType;
import com.multiclouddrive.vfs.model.VirtualNodeStatus;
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
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link DedupGroupQueryServiceImpl} 纯单元测试
 */
@ExtendWith(MockitoExtension.class)
class DedupGroupQueryServiceImplTest {

    /**
     * 模拟查重任务表 Mapper
     */
    @Mock
    private DedupTaskMapper dedupTaskMapper;

    /**
     * 模拟冗余簇表 Mapper
     */
    @Mock
    private DedupGroupMapper dedupGroupMapper;

    /**
     * 模拟冗余簇成员表 Mapper
     */
    @Mock
    private DedupGroupItemMapper dedupGroupItemMapper;

    /**
     * 模拟存储源表 Mapper
     */
    @Mock
    private StorageSourceMapper storageSourceMapper;

    /**
     * 待测查询服务
     */
    @InjectMocks
    private DedupGroupQueryServiceImpl service;

    /**
     * 验证缺省任务且无历史 COMPLETED 任务时返回安全空分页，显式缺失任务返回 404
     */
    @Test
    void shouldReturnEmptyPageWhenNoCompletedTaskAnd404WhenExplicitTaskMissing() {
        when(dedupTaskMapper.selectLatestByStatus(DedupTaskStatus.COMPLETED)).thenReturn(null);
        DedupGroupPageResponse empty = service.listGroups(
            new QueryParams(null, null, null, null, null, null, null, null)
        );
        assertThat(empty.task()).isNull();
        assertThat(empty.total()).isZero();
        assertThat(empty.page()).isEqualTo(1);
        assertThat(empty.pageSize()).isEqualTo(10);
        assertThat(empty.items()).isEmpty();
        verify(dedupGroupMapper, never()).selectTaskGroupSummary(any());

        when(dedupTaskMapper.selectById(99L)).thenReturn(null);
        assertThatThrownBy(() -> service.listGroups(new QueryParams(99L, null, null, null, null, null, 1, 10)))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(ErrorCode.NOT_FOUND);
    }

    /**
     * 验证分页、ID、状态与排序参数越界或非法时均返回 400
     */
    @Test
    void shouldRejectInvalidFilterAndSortParameters() {
        List<QueryParams> invalidList = List.of(
            new QueryParams(0L, null, null, null, null, null, 1, 10),
            new QueryParams(null, null, 0L, null, null, null, 1, 10),
            new QueryParams(null, null, null, null, null, null, 0, 10),
            new QueryParams(null, null, null, null, null, null, 1, 0),
            new QueryParams(null, null, null, null, null, null, 1, 51),
            new QueryParams(null, null, null, "UNKNOWN", null, null, 1, 10),
            new QueryParams(null, null, null, null, "invalidField", null, 1, 10),
            new QueryParams(null, null, null, null, "fileSize", "up", 1, 10)
        );
        for (QueryParams invalid : invalidList) {
            assertThatThrownBy(() -> service.listGroups(invalid))
                .isInstanceOf(BusinessException.class)
                .extracting(ex -> ((BusinessException) ex).getErrorCode())
                .isEqualTo(ErrorCode.BAD_REQUEST);
        }
    }

    /**
     * 验证两段式聚合查询、通配符转义、实时状态派生与共享物理对象去重释放空间核算
     */
    @Test
    void shouldAggregateLiveGroupStatusAndDeduplicatePhysicalObjectsInTwoQueries() {
        DedupTask task = buildTask(10L, 5L);
        StorageSource source = new StorageSource();
        source.setId(5L);
        source.setName("主仓");
        TaskSummaryRow summary = new TaskSummaryRow();
        summary.setTotalGroups(3);
        summary.setPendingGroups(2);
        summary.setResolvedGroups(1);
        summary.setInitialReclaimableBytes(7000L);
        summary.setRemainingReclaimableBytes(1000L);

        GroupPageRow g1 = buildRow(1L, 10L, 1000L, 3, 2000L);
        GroupPageRow g2 = buildRow(2L, 10L, 5000L, 2, 5000L);
        GroupPageRow g3 = buildRow(3L, 10L, 3000L, 2, 0L);

        when(dedupTaskMapper.selectLatestByStatus(DedupTaskStatus.COMPLETED)).thenReturn(task);
        when(storageSourceMapper.selectById(5L)).thenReturn(source);
        when(dedupGroupMapper.selectTaskGroupSummary(10L)).thenReturn(summary);
        when(dedupGroupMapper.countGroups(10L, "%a\\\\\\_\\%b%", 5L, "PENDING")).thenReturn(3L);
        when(dedupGroupMapper.selectGroupPage(10L, "%a\\\\\\_\\%b%", 5L, "PENDING", "FILE_SIZE_ASC", 10, 0L))
            .thenReturn(List.of(g1, g2, g3));
        when(dedupGroupItemMapper.selectMembersByGroupIds(List.of(1L, 2L, 3L))).thenReturn(List.of(
            buildMember(11L, 1L, 101L, 1001L, VirtualNodeStatus.ACTIVE, true),
            buildMember(12L, 1L, 102L, 1002L, VirtualNodeStatus.ACTIVE, false),
            buildMember(13L, 1L, 103L, 1003L, VirtualNodeStatus.RECYCLED, false),
            buildMember(21L, 2L, 201L, 2001L, VirtualNodeStatus.ACTIVE, true),
            buildMember(22L, 2L, 202L, 2002L, VirtualNodeStatus.RECYCLED, false),
            buildMember(31L, 3L, 301L, 3001L, VirtualNodeStatus.ACTIVE, true),
            buildMember(32L, 3L, 302L, 3001L, VirtualNodeStatus.ACTIVE, false)
        ));

        DedupGroupPageResponse resp = service.listGroups(
            new QueryParams(null, "a\\_%b", 5L, "pending", "fileSize", "ASC", 1, 10)
        );
        assertThat(resp.task().scopeSourceName()).isEqualTo("主仓");
        assertThat(resp.summary().pendingGroups()).isEqualTo(2);
        assertThat(resp.items()).hasSize(3);

        assertThat(resp.items().get(0).activeFileCount()).isEqualTo(2);
        assertThat(resp.items().get(0).remainingReclaimableBytes()).isEqualTo(1000L);
        assertThat(resp.items().get(0).groupStatus()).isEqualTo("PENDING");

        assertThat(resp.items().get(1).activeFileCount()).isEqualTo(1);
        assertThat(resp.items().get(1).remainingReclaimableBytes()).isZero();
        assertThat(resp.items().get(1).groupStatus()).isEqualTo("RESOLVED");

        assertThat(resp.items().get(2).activeFileCount()).isEqualTo(2);
        assertThat(resp.items().get(2).remainingReclaimableBytes()).isZero();
        assertThat(resp.items().get(2).groupStatus()).isEqualTo("PENDING");

        verify(dedupGroupItemMapper).selectMembersByGroupIds(eq(List.of(1L, 2L, 3L)));
    }

    /**
     * 验证越界页码短路跳过分页明细查询但保留任务汇总与总数
     */
    @Test
    void shouldShortCircuitOutOfRangePageWhileKeepingSummary() {
        when(dedupTaskMapper.selectById(10L)).thenReturn(buildTask(10L, null));
        when(dedupGroupMapper.selectTaskGroupSummary(10L)).thenReturn(new TaskSummaryRow());
        when(dedupGroupMapper.countGroups(10L, null, null, "ALL")).thenReturn(5L);

        DedupGroupPageResponse resp = service.listGroups(new QueryParams(10L, null, null, null, null, null, 2, 10));
        assertThat(resp.total()).isEqualTo(5L);
        assertThat(resp.items()).isEmpty();
        verify(dedupGroupMapper, never()).selectGroupPage(any(), any(), any(), any(), any(), eq(10), eq(10L));
        verify(dedupGroupItemMapper, never()).selectMembersByGroupIds(any());
    }

    private DedupTask buildTask(Long id, Long scopeSourceId) {
        DedupTask task = new DedupTask();
        task.setId(id);
        task.setScopeSourceId(scopeSourceId);
        task.setStatus(DedupTaskStatus.COMPLETED);
        task.setStartedAt(Instant.parse("2026-12-30T10:00:00Z"));
        task.setFinishedAt(Instant.parse("2026-12-30T10:00:01Z"));
        return task;
    }

    private GroupPageRow buildRow(Long id, Long taskId, long fileSize, int fileCount, long reclaimable) {
        GroupPageRow row = new GroupPageRow();
        row.setId(id);
        row.setTaskId(taskId);
        row.setMatchType(DedupMatchType.EXACT_SHA256);
        row.setFingerprint("a".repeat(64));
        row.setFileSize(fileSize);
        row.setFileCount(fileCount);
        row.setReclaimableBytes(reclaimable);
        return row;
    }

    private DedupGroupMemberProjection buildMember(
        Long itemId,
        Long groupId,
        Long nodeId,
        Long fileObjectId,
        VirtualNodeStatus nodeStatus,
        boolean recommended
    ) {
        DedupGroupMemberProjection p = new DedupGroupMemberProjection();
        p.setItemId(itemId);
        p.setGroupId(groupId);
        p.setVirtualNodeId(nodeId);
        p.setFileObjectId(fileObjectId);
        p.setNodeStatus(nodeStatus);
        p.setRecommended(recommended);
        p.setActionStatus(DedupItemActionStatus.PENDING);
        p.setParentId(0L);
        p.setFileName("f-" + nodeId + ".bin");
        p.setLogicalPath("/f-" + nodeId + ".bin");
        p.setStorageSourceId(5L);
        p.setStorageSourceName("主仓");
        p.setStorageSourceType(StorageType.LOCAL);
        p.setStorageHealthStatus(HealthStatus.ONLINE);
        return p;
    }
}
