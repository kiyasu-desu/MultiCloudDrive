package com.multiclouddrive.recycle.service.impl;

import com.multiclouddrive.common.api.ErrorCode;
import com.multiclouddrive.common.exception.BusinessException;
import com.multiclouddrive.recycle.dto.RecycleItemResponse;
import com.multiclouddrive.recycle.dto.RecycleListResponse;
import com.multiclouddrive.recycle.model.RecycledNodeProjection;
import com.multiclouddrive.storage.model.HealthStatus;
import com.multiclouddrive.storage.model.StorageType;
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
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * {@link RecycleQueryServiceImpl} 单元测试
 */
@ExtendWith(MockitoExtension.class)
class RecycleQueryServiceImplTest {

    /**
     * 测试基准时间戳
     */
    private static final Instant T1 = Instant.parse("2026-12-29T01:00:00Z");

    /**
     * 较晚时间戳
     */
    private static final Instant T2 = Instant.parse("2026-12-29T02:00:00Z");

    /**
     * 最新时间戳
     */
    private static final Instant T3 = Instant.parse("2026-12-29T03:00:00Z");

    /**
     * 虚拟节点 Mapper 模拟对象
     */
    @Mock
    private VirtualNodeMapper virtualNodeMapper;

    /**
     * 被测回收站列表查询服务
     */
    @InjectMocks
    private RecycleQueryServiceImpl recycleQueryService;

    /**
     * 验证回收站为空或 Mapper 返回 {@code null} 时返回全零汇总
     */
    @Test
    void shouldReturnEmptySummaryWhenRecycleBinIsEmpty() {
        when(virtualNodeMapper.selectTopLevelRecycledWithStats()).thenReturn(List.of());
        assertThat(recycleQueryService.listRecycled(null, null, null, null)).isEqualTo(RecycleListResponse.empty());

        when(virtualNodeMapper.selectTopLevelRecycledWithStats()).thenReturn(null);
        assertThat(recycleQueryService.listRecycled("abc", VirtualNodeType.FILE, "size", "asc"))
            .isEqualTo(RecycleListResponse.empty());
    }

    /**
     * 验证关键词与类型筛选不改变全局汇总统计，且关键词同时匹配名称与原逻辑路径
     */
    @Test
    void shouldPreserveGlobalSummaryWhileApplyingKeywordAndNodeTypeFilters() {
        RecycledNodeProjection dirDocs = dir(1L, "Docs", "/work/Docs", T2, 2, 1, 200L, true);
        RecycledNodeProjection filePdf = file(2L, "report.pdf", "/archive/report.pdf", T3, 50L, false);
        RecycledNodeProjection fileTxt = file(3L, "note.txt", "/docs/note.txt", T1, 20L, true);
        when(virtualNodeMapper.selectTopLevelRecycledWithStats()).thenReturn(List.of(dirDocs, filePdf, fileTxt));

        RecycleListResponse byKeyword = recycleQueryService.listRecycled("  docs ", null, null, null);
        assertThat(byKeyword.totalCount()).isEqualTo(3);
        assertThat(byKeyword.dirCount()).isEqualTo(1);
        assertThat(byKeyword.fileCount()).isEqualTo(2);
        assertThat(byKeyword.totalBytes()).isEqualTo(270L);
        assertThat(byKeyword.filteredCount()).isEqualTo(2);
        assertThat(byKeyword.items()).extracting(RecycleItemResponse::id).containsExactly(1L, 3L);

        RecycleListResponse byType = recycleQueryService.listRecycled(null, VirtualNodeType.DIR, null, null);
        assertThat(byType.totalCount()).isEqualTo(3);
        assertThat(byType.totalBytes()).isEqualTo(270L);
        assertThat(byType.filteredCount()).isEqualTo(1);
        assertThat(byType.items().getFirst().id()).isEqualTo(1L);
    }

    /**
     * 验证按删除时间、名称与总字节数排序及空时间戳置末和同值确定性兜底
     */
    @Test
    void shouldSortByDeletedAtNameAndTotalSizeDeterministically() {
        RecycledNodeProjection alpha = file(1L, "alpha.bin", "/alpha.bin", T1, 300L, true);
        RecycledNodeProjection betaDir = dir(2L, "Beta", "/Beta", T2, 1, 1, 100L, true);
        RecycledNodeProjection gammaSameTime = file(3L, "gamma.bin", "/gamma.bin", T2, 100L, false);
        RecycledNodeProjection noTime = file(4L, "zeta.bin", "/zeta.bin", null, 500L, true);
        when(virtualNodeMapper.selectTopLevelRecycledWithStats())
            .thenReturn(List.of(alpha, betaDir, gammaSameTime, noTime));

        assertThat(recycleQueryService.listRecycled(null, null, null, null).items())
            .extracting(RecycleItemResponse::id).containsExactly(2L, 3L, 1L, 4L);
        assertThat(recycleQueryService.listRecycled(null, null, "deletedAt", "asc").items())
            .extracting(RecycleItemResponse::id).containsExactly(1L, 2L, 3L, 4L);
        assertThat(recycleQueryService.listRecycled(null, null, "name", "asc").items())
            .extracting(RecycleItemResponse::id).containsExactly(1L, 2L, 3L, 4L);
        assertThat(recycleQueryService.listRecycled(null, null, "name", "desc").items())
            .extracting(RecycleItemResponse::id).containsExactly(4L, 3L, 2L, 1L);
        assertThat(recycleQueryService.listRecycled(null, null, "size", "desc").items())
            .extracting(RecycleItemResponse::id).containsExactly(4L, 1L, 2L, 3L);
        assertThat(recycleQueryService.listRecycled(null, null, "size", "asc").items())
            .extracting(RecycleItemResponse::id).containsExactly(2L, 3L, 1L, 4L);
    }

    /**
     * 验证非法排序字段与方向在查询数据库前即抛出 400
     */
    @Test
    void shouldRejectInvalidSortByAndSortOrderWithoutQueryingMapper() {
        assertThatThrownBy(() -> recycleQueryService.listRecycled(null, null, "updatedAt", "desc"))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(ErrorCode.BAD_REQUEST);
        assertThatThrownBy(() -> recycleQueryService.listRecycled(null, null, "size", "up"))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(ErrorCode.BAD_REQUEST);
        verifyNoInteractions(virtualNodeMapper);
    }

    private RecycledNodeProjection dir(
        long id, String name, String path, Instant deletedAt,
        int childCount, int fileCount, long totalSize, boolean parentAvailable
    ) {
        RecycledNodeProjection p = new RecycledNodeProjection();
        p.setId(id);
        p.setParentId(0L);
        p.setNodeType(VirtualNodeType.DIR);
        p.setName(name);
        p.setLogicalPath(path);
        p.setStatus(VirtualNodeStatus.RECYCLED);
        p.setOriginalParentId(parentAvailable ? 0L : 99L);
        p.setOriginalParentAvailable(parentAvailable);
        p.setDeletedAt(deletedAt);
        p.setCreatedAt(T1);
        p.setUpdatedAt(T1);
        p.setChildCount(childCount);
        p.setFileCount(fileCount);
        p.setTotalSize(totalSize);
        return p;
    }

    private RecycledNodeProjection file(
        long id, String name, String path, Instant deletedAt, long size, boolean parentAvailable
    ) {
        RecycledNodeProjection p = dir(id, name, path, deletedAt, 0, 1, size, parentAvailable);
        p.setNodeType(VirtualNodeType.FILE);
        p.setFileObjectId(id + 100L);
        p.setFileSize(size);
        p.setMimeType("application/octet-stream");
        p.setStorageSourceId(1L);
        p.setStorageSourceName("local");
        p.setStorageSourceType(StorageType.LOCAL);
        p.setStorageHealthStatus(HealthStatus.ONLINE);
        return p;
    }
}
