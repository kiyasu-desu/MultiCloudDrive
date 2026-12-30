package com.multiclouddrive.dedup.service.impl;

import com.multiclouddrive.common.api.ErrorCode;
import com.multiclouddrive.common.exception.BusinessException;
import com.multiclouddrive.dedup.entity.DedupGroup;
import com.multiclouddrive.dedup.entity.DedupGroupItem;
import com.multiclouddrive.dedup.entity.DedupTask;
import com.multiclouddrive.dedup.mapper.DedupGroupItemMapper;
import com.multiclouddrive.dedup.mapper.DedupGroupMapper;
import com.multiclouddrive.dedup.mapper.DedupTaskMapper;
import com.multiclouddrive.dedup.model.DedupItemActionStatus;
import com.multiclouddrive.dedup.model.DedupMatchType;
import com.multiclouddrive.dedup.model.DedupScanCandidate;
import com.multiclouddrive.dedup.model.DedupTaskStatus;
import com.multiclouddrive.dedup.model.HashLoadOutcome;
import com.multiclouddrive.dedup.model.HashLoadOutcome.Status;
import com.multiclouddrive.dedup.service.DedupFunnelExecutor.ExecutionOptions;
import com.multiclouddrive.dedup.support.DedupHashLoader;
import com.multiclouddrive.dedup.support.DedupHashLoader.TargetObject;
import com.multiclouddrive.storage.model.HealthStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link DedupFunnelExecutorImpl} 单元测试（覆盖三级收敛、共享对象去重、并发复核、脱敏告警与异常收口）
 */
@ExtendWith(MockitoExtension.class)
class DedupFunnelExecutorImplTest {

    /**
     * 测试查重任务主键 ID
     */
    private static final long TASK_ID = 1L;

    /**
     * 基准时间
     */
    private static final Instant BASE_TIME = Instant.parse("2026-12-30T08:00:00Z");

    /**
     * 查重任务表 Mapper Mock
     */
    @Mock
    private DedupTaskMapper dedupTaskMapper;

    /**
     * 冗余簇表 Mapper Mock
     */
    @Mock
    private DedupGroupMapper dedupGroupMapper;

    /**
     * 冗余簇成员表 Mapper Mock
     */
    @Mock
    private DedupGroupItemMapper dedupGroupItemMapper;

    /**
     * 哈希懒加载器 Mock
     */
    @Mock
    private DedupHashLoader dedupHashLoader;

    /**
     * 事务模板 Mock
     */
    @Mock
    private TransactionTemplate transactionTemplate;

    /**
     * 被测三级漏斗查重引擎实现
     */
    private DedupFunnelExecutorImpl executor;

    @BeforeEach
    void setUp() {
        executor = new DedupFunnelExecutorImpl(
            dedupTaskMapper, dedupGroupMapper, dedupGroupItemMapper, dedupHashLoader, transactionTemplate
        );
        lenient().when(transactionTemplate.execute(any())).thenAnswer(invocation -> {
            TransactionCallback<?> callback = invocation.getArgument(0);
            return callback.doInTransaction(null);
        });
        AtomicLong groupSeq = new AtomicLong(100L);
        lenient().doAnswer(invocation -> {
            DedupGroup group = invocation.getArgument(0);
            group.setId(groupSeq.incrementAndGet());
            return 1;
        }).when(dedupGroupMapper).insert(any(DedupGroup.class));
        lenient().when(dedupTaskMapper.markCompleted(
            anyLong(), anyInt(), anyInt(), anyInt(), anyInt(), anyLong(), any(), any(Instant.class)
        )).thenReturn(1);
    }

    /**
     * 验证 L1 -> L2 -> L3 逐级收敛、按 {@code file_object_id} 去重算哈希与小文件 L2 双算复用
     */
    @Test
    void shouldConvergeAcrossThreeLevelsDeduplicateObjectHashingAndReuseSmallFileSha() {
        DedupTask task = runningTask(null);
        DedupScanCandidate uniqueSize = candidate(1L, 11L, 1L, 123L, "/u.bin", HealthStatus.ONLINE, 50);
        DedupScanCandidate l2DiffA = candidate(2L, 12L, 1L, 10000L, "/d1.bin", HealthStatus.ONLINE, 50);
        DedupScanCandidate l2DiffB = candidate(3L, 13L, 2L, 10000L, "/d2.bin", HealthStatus.ONLINE, 50);
        DedupScanCandidate l3DiffA = candidate(4L, 14L, 1L, 12000L, "/m1.bin", HealthStatus.ONLINE, 50);
        DedupScanCandidate l3DiffB = candidate(5L, 15L, 2L, 12000L, "/m2.bin", HealthStatus.ONLINE, 50);
        // 500B 小文件：节点 6 和 7 共享 fo=16，节点 8 指向 fo=17（同一 sha256）
        DedupScanCandidate sharedA = candidate(6L, 16L, 1L, 500L, "/bak/s.txt", HealthStatus.ONLINE, 80);
        DedupScanCandidate sharedB = candidate(7L, 16L, 1L, 500L, "/s.txt", HealthStatus.ONLINE, 80);
        DedupScanCandidate exactOther = candidate(8L, 17L, 2L, 500L, "/s.txt", HealthStatus.DEGRADED, 90);
        List<DedupScanCandidate> all = List.of(
            uniqueSize, l2DiffA, l2DiffB, l3DiffA, l3DiffB, sharedA, sharedB, exactOther
        );

        when(dedupTaskMapper.selectById(TASK_ID)).thenReturn(task, completedTask(TASK_ID));
        when(dedupTaskMapper.selectScanCandidates(null)).thenReturn(all);
        when(dedupTaskMapper.selectActiveCandidatesByNodeIdsForShare(any()))
            .thenReturn(List.of(sharedA, sharedB, exactOther));

        when(dedupHashLoader.ensureQuickHash(any(), any())).thenAnswer(inv -> {
            TargetObject t = inv.getArgument(0);
            return switch (t.fileObjectId().intValue()) {
                case 12 -> HashLoadOutcome.loaded("q-l2-a", null, t.storageSourceId());
                case 13 -> HashLoadOutcome.loaded("q-l2-b", null, t.storageSourceId());
                case 14, 15 -> HashLoadOutcome.loaded("q-same-l2", null, t.storageSourceId());
                case 16, 17 -> HashLoadOutcome.loaded("q-small", "sha-small-dup", t.storageSourceId());
                default -> throw new AssertionError("unexpected objectId: " + t.fileObjectId());
            };
        });
        when(dedupHashLoader.ensureSha256(any(), any())).thenAnswer(inv -> {
            TargetObject t = inv.getArgument(0);
            return switch (t.fileObjectId().intValue()) {
                case 14 -> HashLoadOutcome.loaded("q-same-l2", "sha-m1", t.storageSourceId());
                case 15 -> HashLoadOutcome.loaded("q-same-l2", "sha-m2", t.storageSourceId());
                case 16, 17 -> {
                    assertThat(t.existingSha256()).isEqualTo("sha-small-dup");
                    yield HashLoadOutcome.cached("q-small", "sha-small-dup", t.storageSourceId());
                }
                default -> throw new AssertionError("unexpected L3 objectId: " + t.fileObjectId());
            };
        });

        executor.executeTask(TASK_ID);

        // L1 淘汰唯一大小 fo=11；L2 对 fo=16 仅调用一次；L3 淘汰 fo=12/13
        verify(dedupHashLoader, times(6)).ensureQuickHash(any(), any());
        verify(dedupHashLoader, times(4)).ensureSha256(any(), any());
        verify(dedupTaskMapper).updateFunnelMetrics(TASK_ID, 8, 7, 5);

        ArgumentCaptor<DedupGroup> groupCaptor = ArgumentCaptor.forClass(DedupGroup.class);
        verify(dedupGroupMapper).insert(groupCaptor.capture());
        DedupGroup group = groupCaptor.getValue();
        assertThat(group.getMatchType()).isEqualTo(DedupMatchType.EXACT_SHA256);
        assertThat(group.getFingerprint()).isEqualTo("sha-small-dup");
        assertThat(group.getFileSize()).isEqualTo(500L);
        assertThat(group.getFileCount()).isEqualTo(3);
        // 3 个逻辑节点仅对应 2 个物理对象（16, 17），可释放空间严格为 500L
        assertThat(group.getReclaimableBytes()).isEqualTo(500L);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<DedupGroupItem>> itemsCaptor = ArgumentCaptor.forClass(List.class);
        verify(dedupGroupItemMapper).insertBatch(itemsCaptor.capture());
        assertThat(itemsCaptor.getValue()).hasSize(3);
        assertThat(itemsCaptor.getValue().getFirst().getVirtualNodeId()).isEqualTo(7L);
        assertThat(itemsCaptor.getValue().getFirst().getRecommended()).isTrue();
        assertThat(itemsCaptor.getValue().get(1).getRecommended()).isFalse();
        assertThat(itemsCaptor.getValue()).allMatch(item -> item.getActionStatus() == DedupItemActionStatus.PENDING);

        verify(dedupTaskMapper).markCompleted(eq(TASK_ID), eq(8), eq(7), eq(5), eq(1), eq(500L), isNull(), any(Instant.class));
    }

    /**
     * 验证写库前实时 {@code ACTIVE} 复核：2 副本删 1 丢弃整簇；3 副本删原主版本则次优节点晋升推荐
     */
    @Test
    void shouldDropSubThresholdGroupAndPromoteNextRecommendedDuringLiveRecheck() {
        DedupTask task = runningTask(null);
        DedupScanCandidate dropA = candidate(1L, 11L, 1L, 1024L, "/a.bin", HealthStatus.ONLINE, 50);
        DedupScanCandidate dropB = candidate(2L, 12L, 1L, 1024L, "/b.bin", HealthStatus.ONLINE, 50);
        DedupScanCandidate keepBest = candidate(3L, 13L, 1L, 2048L, "/main.bin", HealthStatus.ONLINE, 90);
        DedupScanCandidate keepSecond = candidate(4L, 14L, 1L, 2048L, "/sub/c.bin", HealthStatus.ONLINE, 80);
        DedupScanCandidate keepThird = candidate(5L, 15L, 2L, 2048L, "/d.bin", HealthStatus.DEGRADED, 50);

        when(dedupTaskMapper.selectById(TASK_ID)).thenReturn(task, completedTask(TASK_ID));
        when(dedupTaskMapper.selectScanCandidates(null))
            .thenReturn(List.of(dropA, dropB, keepBest, keepSecond, keepThird));
        when(dedupHashLoader.ensureQuickHash(any(), any())).thenAnswer(inv -> {
            TargetObject t = inv.getArgument(0);
            String q = t.fileSize() == 1024L ? "q1" : "q2";
            return HashLoadOutcome.loaded(q, null, t.storageSourceId());
        });
        when(dedupHashLoader.ensureSha256(any(), any())).thenAnswer(inv -> {
            TargetObject t = inv.getArgument(0);
            String sha = t.fileSize() == 1024L ? "sha-drop" : "sha-keep";
            return HashLoadOutcome.loaded(t.existingQuickHash(), sha, t.storageSourceId());
        });
        // 复核时节点 2（dropB）与节点 3（keepBest）已被并发删除
        when(dedupTaskMapper.selectActiveCandidatesByNodeIdsForShare(any()))
            .thenReturn(List.of(dropA, keepSecond, keepThird));

        executor.executeTask(TASK_ID);

        ArgumentCaptor<DedupGroup> groupCaptor = ArgumentCaptor.forClass(DedupGroup.class);
        verify(dedupGroupMapper).insert(groupCaptor.capture());
        assertThat(groupCaptor.getValue().getFingerprint()).isEqualTo("sha-keep");
        assertThat(groupCaptor.getValue().getFileCount()).isEqualTo(2);
        assertThat(groupCaptor.getValue().getReclaimableBytes()).isEqualTo(2048L);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<DedupGroupItem>> itemsCaptor = ArgumentCaptor.forClass(List.class);
        verify(dedupGroupItemMapper).insertBatch(itemsCaptor.capture());
        assertThat(itemsCaptor.getValue().getFirst().getVirtualNodeId()).isEqualTo(4L);
        assertThat(itemsCaptor.getValue().getFirst().getRecommended()).isTrue();
        verify(dedupTaskMapper).markCompleted(eq(TASK_ID), eq(5), eq(5), eq(5), eq(1), eq(2048L), isNull(), any(Instant.class));
    }

    /**
     * 验证部分跳过文件聚合脱敏告警并按 {@code maxWarningEntries} 截断（不含 {@code objectKey}）
     */
    @Test
    void shouldTruncateSanitizedWarningSummaryWhenPartialObjectsSkipped() {
        DedupTask task = runningTask(null);
        List<DedupScanCandidate> candidates = new ArrayList<>();
        for (int i = 1; i <= 4; i++) {
            DedupScanCandidate c = candidate(i, 100L + i, i, 4096L, "/f" + i + ".bin", HealthStatus.OFFLINE, 50);
            c.setObjectKey("secret/path/item-" + i + ".bin");
            candidates.add(c);
        }
        when(dedupTaskMapper.selectById(TASK_ID)).thenReturn(task, completedTask(TASK_ID));
        when(dedupTaskMapper.selectScanCandidates(null)).thenReturn(candidates);
        when(dedupHashLoader.ensureQuickHash(any(), any())).thenAnswer(inv -> {
            TargetObject t = inv.getArgument(0);
            return HashLoadOutcome.skipped(
                Status.SKIPPED_SOURCE_UNAVAILABLE, t.storageSourceId(),
                "存储源 #" + t.storageSourceId() + " 当前离线，已跳过"
            );
        });

        executor.executeTask(TASK_ID, new ExecutionOptions(2, 2));

        ArgumentCaptor<String> warningCaptor = ArgumentCaptor.forClass(String.class);
        verify(dedupTaskMapper).markCompleted(
            eq(TASK_ID), eq(4), eq(4), eq(0), eq(0), eq(0L), warningCaptor.capture(), any(Instant.class)
        );
        String warning = warningCaptor.getValue();
        assertThat(warning).isNotBlank()
            .contains("跳过")
            .contains("其余")
            .doesNotContain("secret/path");
        verify(dedupGroupMapper, never()).insert(any(DedupGroup.class));
    }

    /**
     * 验证非法任务状态拦截与未预期运行时异常原子收敛为 {@code FAILED}
     */
    @Test
    void shouldRejectInvalidTaskStateAndMarkFailedOnUnexpectedException() {
        when(dedupTaskMapper.selectById(99L)).thenReturn(null);
        assertThatThrownBy(() -> executor.executeTask(99L))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(ErrorCode.NOT_FOUND);

        when(dedupTaskMapper.selectById(2L)).thenReturn(completedTask(2L));
        assertThatThrownBy(() -> executor.executeTask(2L))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(ErrorCode.CONFLICT);

        when(dedupTaskMapper.selectById(TASK_ID)).thenReturn(runningTask(null));
        when(dedupTaskMapper.selectScanCandidates(null)).thenThrow(new IllegalStateException("db timeout secret"));
        assertThatThrownBy(() -> executor.executeTask(TASK_ID))
            .isInstanceOf(IllegalStateException.class);

        ArgumentCaptor<String> errorCaptor = ArgumentCaptor.forClass(String.class);
        verify(dedupTaskMapper).markFailed(
            eq(TASK_ID), anyInt(), anyInt(), anyInt(), errorCaptor.capture(), any(Instant.class)
        );
        assertThat(errorCaptor.getValue()).contains("IllegalStateException").doesNotContain("secret");
        verify(dedupTaskMapper, never()).markCompleted(
            anyLong(), anyInt(), anyInt(), anyInt(), anyInt(), anyLong(), any(), any()
        );
    }

    /**
     * 验证并发执行或任务已被置 {@code FAILED}（{@code markCompleted} 返回 0）时中止写入，避免产生重复或孤儿冗余簇
     */
    @Test
    void shouldAbortGroupPersistenceWhenTaskAlreadyCompletedOrFailed() {
        DedupTask task = runningTask(null);
        DedupScanCandidate a = candidate(1L, 11L, 1L, 1024L, "/a.bin", HealthStatus.ONLINE, 50);
        DedupScanCandidate b = candidate(2L, 12L, 1L, 1024L, "/b.bin", HealthStatus.ONLINE, 50);

        when(dedupTaskMapper.selectById(TASK_ID)).thenReturn(task);
        when(dedupTaskMapper.selectScanCandidates(null)).thenReturn(List.of(a, b));
        when(dedupHashLoader.ensureQuickHash(any(), any()))
            .thenAnswer(inv -> HashLoadOutcome.loaded("q-same", null, 1L));
        when(dedupHashLoader.ensureSha256(any(), any()))
            .thenAnswer(inv -> HashLoadOutcome.loaded("q-same", "sha-same", 1L));
        when(dedupTaskMapper.selectActiveCandidatesByNodeIdsForShare(any())).thenReturn(List.of(a, b));
        when(dedupTaskMapper.markCompleted(
            eq(TASK_ID), anyInt(), anyInt(), anyInt(), anyInt(), anyLong(), any(), any(Instant.class)
        )).thenReturn(0);

        assertThatThrownBy(() -> executor.executeTask(TASK_ID))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(ErrorCode.CONFLICT);

        verify(dedupGroupMapper, never()).insert(any(DedupGroup.class));
        verify(dedupGroupItemMapper, never()).insertBatch(any());
    }

    /**
     * 验证实时 {@code FOR SHARE} 复核查询在节点数超过单批上限时按 {@code id ASC} 去重分片执行并合并结果
     */
    @Test
    void shouldChunkLiveRecheckQueryInAscendingOrderWhenNodeIdsExceedChunkSize() {
        DedupTaskMapper mapper = mock(DedupTaskMapper.class);
        when(mapper.selectActiveCandidatesByNodeIdsForShare(any())).thenCallRealMethod();
        when(mapper.selectActiveCandidatesByNodeIdsForShareInternal(any())).thenAnswer(inv -> {
            Collection<Long> chunk = inv.getArgument(0);
            List<DedupScanCandidate> rows = new ArrayList<>(chunk.size());
            for (Long id : chunk) {
                rows.add(candidate(id, id, 1L, 1024L, "/f" + id + ".bin", HealthStatus.ONLINE, 50));
            }
            return rows;
        });

        List<Long> rawIds = new ArrayList<>(2505);
        for (long i = 1; i <= 2501; i++) {
            rawIds.add(i);
        }
        rawIds.add(1L);
        rawIds.add(500L);
        rawIds.add(null);
        Collections.reverse(rawIds);

        List<DedupScanCandidate> result = mapper.selectActiveCandidatesByNodeIdsForShare(rawIds);

        assertThat(result).hasSize(2501);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Collection<Long>> chunkCaptor = ArgumentCaptor.forClass(Collection.class);
        verify(mapper, times(3)).selectActiveCandidatesByNodeIdsForShareInternal(chunkCaptor.capture());
        List<Collection<Long>> chunks = chunkCaptor.getAllValues();
        assertThat(chunks.get(0)).hasSize(1000).first().isEqualTo(1L);
        assertThat(chunks.get(1)).hasSize(1000).first().isEqualTo(1001L);
        assertThat(chunks.get(2)).hasSize(501).first().isEqualTo(2001L);
    }

    /**
     * 验证期望单源扫描但任务进入执行前目标空源被删除（外键置空）时直接终止为 {@code FAILED}，绝不升级为全库扫描
     */
    @Test
    void shouldFailTaskInsteadOfExpandingToFullScanWhenExpectedScopeSourceDeleted() {
        DedupTask task = runningTask(null);
        DedupTask failed = new DedupTask();
        failed.setId(TASK_ID);
        failed.setStatus(DedupTaskStatus.FAILED);
        when(dedupTaskMapper.selectById(TASK_ID)).thenReturn(task, failed);
        when(dedupTaskMapper.markFailed(eq(TASK_ID), eq(0), eq(0), eq(0), any(), any(Instant.class))).thenReturn(1);

        DedupTask result = executor.executeTask(TASK_ID, 10L, ExecutionOptions.defaults());
        assertThat(result.getStatus()).isEqualTo(DedupTaskStatus.FAILED);
        verify(dedupTaskMapper, never()).selectScanCandidates(any());
        verify(dedupTaskMapper).markFailed(eq(TASK_ID), eq(0), eq(0), eq(0), any(), any(Instant.class));
    }

    private DedupTask runningTask(Long scopeSourceId) {
        DedupTask task = new DedupTask();
        task.setId(TASK_ID);
        task.setScopeSourceId(scopeSourceId);
        task.setStatus(DedupTaskStatus.RUNNING);
        task.setStartedAt(BASE_TIME);
        return task;
    }

    private DedupTask completedTask(Long id) {
        DedupTask task = new DedupTask();
        task.setId(id);
        task.setStatus(DedupTaskStatus.COMPLETED);
        task.setStartedAt(BASE_TIME);
        task.setFinishedAt(BASE_TIME.plusSeconds(1));
        return task;
    }

    private DedupScanCandidate candidate(
        long nodeId,
        long fileObjectId,
        long sourceId,
        long fileSize,
        String logicalPath,
        HealthStatus healthStatus,
        int weight
    ) {
        DedupScanCandidate c = new DedupScanCandidate();
        c.setVirtualNodeId(nodeId);
        c.setFileObjectId(fileObjectId);
        c.setStorageSourceId(sourceId);
        c.setObjectKey("obj-" + fileObjectId);
        c.setFileSize(fileSize);
        c.setLogicalPath(logicalPath);
        c.setCreatedAt(BASE_TIME);
        c.setStorageHealthStatus(healthStatus);
        c.setStoragePriorityWeight(weight);
        return c;
    }
}
