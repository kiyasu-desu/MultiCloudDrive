package com.multiclouddrive.dedup.service.impl;

import com.multiclouddrive.common.api.ErrorCode;
import com.multiclouddrive.common.exception.BusinessException;
import com.multiclouddrive.config.DedupProperties;
import com.multiclouddrive.dedup.dto.DedupScanRequest;
import com.multiclouddrive.dedup.dto.DedupTaskResponse;
import com.multiclouddrive.dedup.entity.DedupTask;
import com.multiclouddrive.dedup.mapper.DedupTaskMapper;
import com.multiclouddrive.dedup.model.DedupTaskStatus;
import com.multiclouddrive.dedup.service.DedupFunnelExecutor;
import com.multiclouddrive.source.entity.StorageSource;
import com.multiclouddrive.source.mapper.StorageSourceMapper;
import com.multiclouddrive.storage.model.HealthStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.core.task.TaskExecutor;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link DedupTaskServiceImpl} 纯单元测试
 */
@ExtendWith(MockitoExtension.class)
class DedupTaskServiceImplTest {

    /**
     * 模拟查重任务表 Mapper
     */
    @Mock
    private DedupTaskMapper dedupTaskMapper;

    /**
     * 模拟存储源表 Mapper
     */
    @Mock
    private StorageSourceMapper storageSourceMapper;

    /**
     * 模拟三级漏斗查重执行引擎
     */
    @Mock
    private DedupFunnelExecutor dedupFunnelExecutor;

    /**
     * 模拟编程式事务模板
     */
    @Mock
    private TransactionTemplate transactionTemplate;

    /**
     * 模拟有界异步任务执行器
     */
    @Mock
    private TaskExecutor dedupScanTaskExecutor;

    /**
     * 查重配置属性
     */
    private DedupProperties dedupProperties;

    /**
     * 待测服务实例
     */
    private DedupTaskServiceImpl service;

    /**
     * 初始化测试夹具
     */
    @BeforeEach
    void setUp() {
        dedupProperties = new DedupProperties();
        dedupProperties.getScan().setSourceFailureCircuitThreshold(3);
        dedupProperties.getScan().setMaxWarningEntries(15);
        lenient().when(transactionTemplate.execute(any())).thenAnswer(invocation -> {
            TransactionCallback<?> callback = invocation.getArgument(0);
            return callback.doInTransaction(mock(TransactionStatus.class));
        });
        lenient().when(dedupTaskMapper.acquireScanAdvisoryLock(anyLong())).thenReturn(1);
        service = new DedupTaskServiceImpl(
            dedupTaskMapper,
            storageSourceMapper,
            dedupFunnelExecutor,
            dedupProperties,
            transactionTemplate,
            dedupScanTaskExecutor
        );
    }

    /**
     * 验证全库与单源触发成功、参数传递以及执行完毕后释放互斥锁
     */
    @Test
    void shouldTriggerFullAndScopedScansAndReleaseMutexAfterCompletion() {
        AtomicLong idSeq = new AtomicLong(100L);
        doAnswer(invocation -> {
            DedupTask task = invocation.getArgument(0);
            task.setId(idSeq.incrementAndGet());
            return 1;
        }).when(dedupTaskMapper).insert(any(DedupTask.class));
        doAnswer(invocation -> {
            Runnable runnable = invocation.getArgument(0);
            runnable.run();
            return null;
        }).when(dedupScanTaskExecutor).execute(any(Runnable.class));

        StorageSource source = buildSource(5L, "本地盘A", HealthStatus.ONLINE);
        when(storageSourceMapper.selectByIdForUpdate(5L)).thenReturn(source);
        when(dedupTaskMapper.countRunningTasks()).thenReturn(0L);

        DedupTaskResponse fullResp = service.triggerScan(null);
        DedupTaskResponse scopedResp = service.triggerScan(new DedupScanRequest(5L));

        assertThat(fullResp.id()).isEqualTo(101L);
        assertThat(fullResp.scopeSourceId()).isNull();
        assertThat(fullResp.scopeSourceName()).isNull();
        assertThat(fullResp.status()).isEqualTo(DedupTaskStatus.RUNNING);
        assertThat(fullResp.durationMs()).isNull();

        assertThat(scopedResp.id()).isEqualTo(102L);
        assertThat(scopedResp.scopeSourceId()).isEqualTo(5L);
        assertThat(scopedResp.scopeSourceName()).isEqualTo("本地盘A");

        ArgumentCaptor<DedupFunnelExecutor.ExecutionOptions> optionsCaptor =
            ArgumentCaptor.forClass(DedupFunnelExecutor.ExecutionOptions.class);
        verify(dedupFunnelExecutor).executeTask(eq(101L), isNull(), optionsCaptor.capture());
        verify(dedupFunnelExecutor).executeTask(eq(102L), eq(5L), any());
        assertThat(optionsCaptor.getValue().sourceFailureCircuitThreshold()).isEqualTo(3);
        assertThat(optionsCaptor.getValue().maxWarningEntries()).isEqualTo(15);
    }

    /**
     * 验证单源范围非法 ID、不存在与 DISABLED 状态均按契约拦截
     */
    @Test
    void shouldRejectInvalidMissingOrDisabledScopeSource() {
        assertThatThrownBy(() -> service.triggerScan(new DedupScanRequest(0L)))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(ErrorCode.BAD_REQUEST);

        when(storageSourceMapper.selectByIdForUpdate(99L)).thenReturn(null);
        assertThatThrownBy(() -> service.triggerScan(new DedupScanRequest(99L)))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(ErrorCode.NOT_FOUND);

        when(storageSourceMapper.selectByIdForUpdate(6L))
            .thenReturn(buildSource(6L, "停用源", HealthStatus.DISABLED));
        assertThatThrownBy(() -> service.triggerScan(new DedupScanRequest(6L)))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(ErrorCode.CONFLICT);

        verify(dedupTaskMapper, never()).insert(any(DedupTask.class));
        verify(dedupScanTaskExecutor, never()).execute(any(Runnable.class));
    }

    /**
     * 验证进程内活跃任务与数据库 RUNNING 任务均触发 409 单任务互斥拦截
     */
    @Test
    void shouldRejectConcurrentScansFromProcessAndDatabaseState() {
        when(dedupTaskMapper.countRunningTasks()).thenReturn(1L);
        assertThatThrownBy(() -> service.triggerScan(null))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(ErrorCode.CONFLICT);
        verify(dedupTaskMapper, never()).insert(any(DedupTask.class));

        when(dedupTaskMapper.countRunningTasks()).thenReturn(0L);
        doAnswer(invocation -> {
            DedupTask task = invocation.getArgument(0);
            task.setId(201L);
            return 1;
        }).when(dedupTaskMapper).insert(any(DedupTask.class));
        AtomicReference<Runnable> capturedTask = new AtomicReference<>();
        doAnswer(invocation -> {
            capturedTask.set(invocation.getArgument(0));
            return null;
        }).when(dedupScanTaskExecutor).execute(any(Runnable.class));

        service.triggerScan(null);
        assertThatThrownBy(() -> service.triggerScan(null))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(ErrorCode.CONFLICT);

        // 模拟自愈：存在本进程活跃任务时必须传入 excludeTaskId 防止误杀
        when(dedupTaskMapper.failStaleRunningTasks(any(), any(), eq(201L))).thenReturn(0);
        assertThat(service.recoverStaleRunningTasks()).isZero();

        capturedTask.get().run();
        when(dedupTaskMapper.failStaleRunningTasks(any(), any(), isNull())).thenReturn(2);
        assertThat(service.recoverStaleRunningTasks()).isEqualTo(2);
    }

    /**
     * 验证异步提交拒绝与后台执行未捕获异常都会标记 FAILED 并释放互斥锁
     */
    @Test
    void shouldMarkFailedAndReleaseMutexOnRejectionOrUnexpectedFailure() {
        AtomicLong idSeq = new AtomicLong(300L);
        doAnswer(invocation -> {
            DedupTask task = invocation.getArgument(0);
            task.setId(idSeq.incrementAndGet());
            return 1;
        }).when(dedupTaskMapper).insert(any(DedupTask.class));
        when(dedupTaskMapper.countRunningTasks()).thenReturn(0L);

        doThrow(new TaskRejectedException("queue full"))
            .when(dedupScanTaskExecutor).execute(any(Runnable.class));
        assertThatThrownBy(() -> service.triggerScan(null))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(ErrorCode.CONFLICT);
        verify(dedupTaskMapper).markFailedPreservingMetrics(eq(301L), any(), any());

        doAnswer(invocation -> {
            Runnable runnable = invocation.getArgument(0);
            runnable.run();
            return null;
        }).when(dedupScanTaskExecutor).execute(any(Runnable.class));
        doThrow(new IllegalStateException("boom"))
            .when(dedupFunnelExecutor).executeTask(eq(302L), isNull(), any());

        DedupTaskResponse accepted = service.triggerScan(null);
        assertThat(accepted.id()).isEqualTo(302L);
        verify(dedupTaskMapper).markFailedPreservingMetrics(eq(302L), any(), any());

        doAnswer(invocation -> null).when(dedupFunnelExecutor).executeTask(eq(303L), isNull(), any());
        assertThat(service.triggerScan(null).id()).isEqualTo(303L);
        verify(dedupTaskMapper, times(3)).insert(any(DedupTask.class));
    }

    /**
     * 验证任务列表与详情查询参数校验、批量源名映射与耗时计算
     */
    @Test
    void shouldListAndGetTasksWithBatchSourceNamesAndDuration() {
        assertThatThrownBy(() -> service.listRecentTasks(0))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(ErrorCode.BAD_REQUEST);
        assertThatThrownBy(() -> service.listRecentTasks(51))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(ErrorCode.BAD_REQUEST);
        assertThatThrownBy(() -> service.getTask(0L))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(ErrorCode.BAD_REQUEST);
        when(dedupTaskMapper.selectById(999L)).thenReturn(null);
        assertThatThrownBy(() -> service.getTask(999L))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(ErrorCode.NOT_FOUND);

        Instant started = Instant.parse("2026-12-30T10:00:00Z");
        Instant finished = started.plusMillis(1250L);
        DedupTask t1 = buildTask(11L, 5L, DedupTaskStatus.COMPLETED, started, finished);
        DedupTask t2 = buildTask(10L, null, DedupTaskStatus.RUNNING, started, null);
        when(dedupTaskMapper.selectRecentTasks(10)).thenReturn(List.of(t1, t2));
        when(storageSourceMapper.selectByIds(any()))
            .thenReturn(List.of(buildSource(5L, "MinIO 主仓", HealthStatus.ONLINE)));

        List<DedupTaskResponse> list = service.listRecentTasks(null);
        assertThat(list).hasSize(2);
        assertThat(list.get(0).scopeSourceName()).isEqualTo("MinIO 主仓");
        assertThat(list.get(0).durationMs()).isEqualTo(1250L);
        assertThat(list.get(1).scopeSourceName()).isNull();
        assertThat(list.get(1).durationMs()).isNull();

        when(dedupTaskMapper.selectById(11L)).thenReturn(t1);
        when(storageSourceMapper.selectById(5L)).thenReturn(buildSource(5L, "MinIO 主仓", HealthStatus.ONLINE));
        DedupTaskResponse detail = service.getTask(11L);
        assertThat(detail.scopeSourceName()).isEqualTo("MinIO 主仓");
        assertThat(detail.reclaimableBytes()).isEqualTo(4096L);
    }

    private StorageSource buildSource(Long id, String name, HealthStatus status) {
        StorageSource source = new StorageSource();
        source.setId(id);
        source.setName(name);
        source.setHealthStatus(status);
        return source;
    }

    private DedupTask buildTask(
        Long id,
        Long scopeSourceId,
        DedupTaskStatus status,
        Instant startedAt,
        Instant finishedAt
    ) {
        DedupTask task = new DedupTask();
        task.setId(id);
        task.setScopeSourceId(scopeSourceId);
        task.setStatus(status);
        task.setScannedFiles(12);
        task.setL1Candidates(6);
        task.setL2Candidates(4);
        task.setDuplicateGroups(2);
        task.setReclaimableBytes(4096L);
        task.setStartedAt(startedAt);
        task.setFinishedAt(finishedAt);
        return task;
    }
}
