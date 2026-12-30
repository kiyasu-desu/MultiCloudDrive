package com.multiclouddrive.dedup.service.impl;

import com.multiclouddrive.common.api.ErrorCode;
import com.multiclouddrive.common.exception.BusinessException;
import com.multiclouddrive.config.DedupAsyncConfig;
import com.multiclouddrive.config.DedupProperties;
import com.multiclouddrive.dedup.dto.DedupScanRequest;
import com.multiclouddrive.dedup.dto.DedupTaskResponse;
import com.multiclouddrive.dedup.entity.DedupTask;
import com.multiclouddrive.dedup.mapper.DedupTaskMapper;
import com.multiclouddrive.dedup.model.DedupTaskStatus;
import com.multiclouddrive.dedup.service.DedupFunnelExecutor;
import com.multiclouddrive.dedup.service.DedupTaskService;
import com.multiclouddrive.source.entity.StorageSource;
import com.multiclouddrive.source.mapper.StorageSourceMapper;
import com.multiclouddrive.storage.model.HealthStatus;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.core.task.TaskExecutor;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 跨源查重异步任务调度、单任务并发互斥与启动僵尸任务自愈服务实现
 */
@Slf4j
@Service
public class DedupTaskServiceImpl implements DedupTaskService, ApplicationListener<ApplicationReadyEvent> {

    /**
     * 合法主键 ID 最小值
     */
    private static final long MIN_VALID_ID = 1L;

    /**
     * 最近任务列表默认返回条数
     */
    private static final int DEFAULT_TASK_LIST_LIMIT = 10;

    /**
     * 最近任务列表允许最小条数
     */
    private static final int MIN_TASK_LIST_LIMIT = 1;

    /**
     * 最近任务列表允许最大条数
     */
    private static final int MAX_TASK_LIST_LIMIT = 50;

    /**
     * 初始漏斗计数值
     */
    private static final int ZERO_COUNT = 0;

    /**
     * 初始可释放字节数
     */
    private static final long ZERO_BYTES = 0L;

    /**
     * 启动自愈收敛僵尸任务时写入的脱敏错误摘要
     */
    private static final String STALE_RUNNING_ERROR_MESSAGE = "服务重启或异常中断导致上次查重任务未完成";

    /**
     * 异步任务投递失败时写入的脱敏错误摘要
     */
    private static final String SUBMISSION_FAILED_MESSAGE = "查重任务调度提交失败，请稍后重试";

    /**
     * 异步执行发生未捕获异常时写入的脱敏错误摘要
     */
    private static final String UNEXPECTED_EXECUTION_MESSAGE = "查重任务执行异常中断，请稍后重试";

    /**
     * 并发任务触发冲突提示文案
     */
    private static final String CONCURRENT_TASK_MESSAGE = "当前已有正在执行的查重任务，请等待完成后重试";

    /**
     * 查重任务表 Mapper
     */
    private final DedupTaskMapper dedupTaskMapper;

    /**
     * 存储源表 Mapper
     */
    private final StorageSourceMapper storageSourceMapper;

    /**
     * 三级漏斗精确查重同步执行引擎
     */
    private final DedupFunnelExecutor dedupFunnelExecutor;

    /**
     * 查重配置属性
     */
    private final DedupProperties dedupProperties;

    /**
     * 编程式短事务模板，确保任务记录先提交后再投递异步线程
     */
    private final TransactionTemplate transactionTemplate;

    /**
     * 显式命名的有界查重扫描异步任务执行器
     */
    private final TaskExecutor dedupScanTaskExecutor;

    /**
     * 进程内任务提交互斥锁（仅包裹短事务与投递，绝不在扫描 I/O 期间持有）
     */
    private final ReentrantLock submissionLock = new ReentrantLock();

    /**
     * 当前进程在途查重任务 ID（用于快速拦截并发提交及防止自愈误杀本进程活跃任务）
     */
    private final AtomicReference<Long> activeTaskId = new AtomicReference<>();

    /**
     * 构造查重任务调度服务
     *
     * @param dedupTaskMapper       查重任务表 Mapper
     * @param storageSourceMapper   存储源表 Mapper
     * @param dedupFunnelExecutor   三级漏斗查重执行引擎
     * @param dedupProperties       查重配置属性
     * @param transactionTemplate   编程式短事务模板
     * @param dedupScanTaskExecutor 显式命名的有界异步扫描执行器
     */
    public DedupTaskServiceImpl(
        DedupTaskMapper dedupTaskMapper,
        StorageSourceMapper storageSourceMapper,
        DedupFunnelExecutor dedupFunnelExecutor,
        DedupProperties dedupProperties,
        TransactionTemplate transactionTemplate,
        @Qualifier(DedupAsyncConfig.DEDUP_SCAN_TASK_EXECUTOR_BEAN) TaskExecutor dedupScanTaskExecutor
    ) {
        this.dedupTaskMapper = dedupTaskMapper;
        this.storageSourceMapper = storageSourceMapper;
        this.dedupFunnelExecutor = dedupFunnelExecutor;
        this.dedupProperties = dedupProperties;
        this.transactionTemplate = transactionTemplate;
        this.dedupScanTaskExecutor = dedupScanTaskExecutor;
    }

    @Override
    public DedupTaskResponse triggerScan(DedupScanRequest request) {
        Long scopeSourceId = request == null ? null : request.scopeSourceId();
        if (scopeSourceId != null && scopeSourceId < MIN_VALID_ID) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "存储源 ID 非法");
        }
        submissionLock.lock();
        try {
            if (activeTaskId.get() != null) {
                throw new BusinessException(ErrorCode.CONFLICT, CONCURRENT_TASK_MESSAGE);
            }
            PreparedScan prepared = transactionTemplate.execute(status -> prepareRunningTask(scopeSourceId));
            if (prepared == null || prepared.task() == null || prepared.task().getId() == null) {
                throw new BusinessException(ErrorCode.INTERNAL_ERROR, "创建查重任务记录失败，请稍后重试");
            }
            Long taskId = prepared.task().getId();
            // 须在 execute 前设置活跃任务标识，避免极快执行器先清空再被回写导致锁泄漏
            activeTaskId.set(taskId);
            try {
                dedupScanTaskExecutor.execute(() -> runAsyncScan(taskId, scopeSourceId));
            } catch (RuntimeException | Error ex) {
                activeTaskId.compareAndSet(taskId, null);
                markTaskFailedSafely(taskId, SUBMISSION_FAILED_MESSAGE);
                log.error("异步查重任务提交失败: taskId={}, errorType={}", taskId, ex.getClass().getSimpleName());
                if (ex instanceof Error error) {
                    throw error;
                }
                if (ex instanceof TaskRejectedException) {
                    throw new BusinessException(ErrorCode.CONFLICT, "查重任务调度繁忙，请稍后重试");
                }
                throw new BusinessException(ErrorCode.INTERNAL_ERROR, "异步查重任务提交失败，请稍后重试");
            }
            log.info("已受理跨源查重异步任务: taskId={}, scopeSourceId={}", taskId, scopeSourceId);
            return DedupTaskResponse.from(prepared.task(), prepared.scopeSourceName());
        } finally {
            submissionLock.unlock();
        }
    }

    @Override
    public List<DedupTaskResponse> listRecentTasks(Integer limit) {
        int resolvedLimit = limit == null ? DEFAULT_TASK_LIST_LIMIT : limit;
        if (resolvedLimit < MIN_TASK_LIST_LIMIT || resolvedLimit > MAX_TASK_LIST_LIMIT) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "任务查询条数必须在 1 到 50 之间");
        }
        List<DedupTask> tasks = dedupTaskMapper.selectRecentTasks(resolvedLimit);
        if (tasks.isEmpty()) {
            return List.of();
        }
        Map<Long, String> sourceNameMap = loadSourceNames(tasks);
        List<DedupTaskResponse> responses = new ArrayList<>(tasks.size());
        for (DedupTask task : tasks) {
            String sourceName = task.getScopeSourceId() == null ? null : sourceNameMap.get(task.getScopeSourceId());
            responses.add(DedupTaskResponse.from(task, sourceName));
        }
        return responses;
    }

    @Override
    public DedupTaskResponse getTask(Long taskId) {
        if (taskId == null || taskId < MIN_VALID_ID) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "查重任务 ID 非法");
        }
        DedupTask task = dedupTaskMapper.selectById(taskId);
        if (task == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "查重任务不存在");
        }
        String sourceName = null;
        if (task.getScopeSourceId() != null) {
            StorageSource source = storageSourceMapper.selectById(task.getScopeSourceId());
            sourceName = source == null ? null : source.getName();
        }
        return DedupTaskResponse.from(task, sourceName);
    }

    @Override
    public int recoverStaleRunningTasks() {
        submissionLock.lock();
        try {
            Long currentActiveTaskId = activeTaskId.get();
            Integer recovered = transactionTemplate.execute(status -> {
                dedupTaskMapper.acquireScanAdvisoryLock(DedupTaskMapper.DEDUP_SCAN_ADVISORY_LOCK_KEY);
                return dedupTaskMapper.failStaleRunningTasks(
                    STALE_RUNNING_ERROR_MESSAGE,
                    nowMicros(),
                    currentActiveTaskId
                );
            });
            int recoveredCount = recovered == null ? ZERO_COUNT : recovered;
            if (recoveredCount > ZERO_COUNT) {
                log.warn("已自动收敛历史异常中断的僵尸查重任务: count={}", recoveredCount);
            }
            return recoveredCount;
        } finally {
            submissionLock.unlock();
        }
    }

    @Override
    public void onApplicationEvent(ApplicationReadyEvent event) {
        try {
            recoverStaleRunningTasks();
        } catch (RuntimeException ex) {
            log.warn("启动阶段自愈僵尸查重任务失败: errorType={}", ex.getClass().getSimpleName());
        }
    }

    private PreparedScan prepareRunningTask(Long scopeSourceId) {
        // 遵循 storage_source -> dedup_task 锁序；单源扫描加行锁防与停用/删除竞态
        String scopeSourceName = null;
        if (scopeSourceId != null) {
            StorageSource source = storageSourceMapper.selectByIdForUpdate(scopeSourceId);
            if (source == null) {
                throw new BusinessException(ErrorCode.NOT_FOUND, "指定的存储源不存在");
            }
            if (source.getHealthStatus() == HealthStatus.DISABLED) {
                throw new BusinessException(ErrorCode.CONFLICT, "指定的存储源已停用，无法发起单源查重扫描");
            }
            scopeSourceName = source.getName();
        }
        dedupTaskMapper.acquireScanAdvisoryLock(DedupTaskMapper.DEDUP_SCAN_ADVISORY_LOCK_KEY);
        if (dedupTaskMapper.countRunningTasks() > ZERO_BYTES) {
            throw new BusinessException(ErrorCode.CONFLICT, CONCURRENT_TASK_MESSAGE);
        }
        DedupTask task = new DedupTask();
        task.setScopeSourceId(scopeSourceId);
        task.setStatus(DedupTaskStatus.RUNNING);
        task.setScannedFiles(ZERO_COUNT);
        task.setL1Candidates(ZERO_COUNT);
        task.setL2Candidates(ZERO_COUNT);
        task.setDuplicateGroups(ZERO_COUNT);
        task.setReclaimableBytes(ZERO_BYTES);
        task.setStartedAt(nowMicros());
        dedupTaskMapper.insert(task);
        return new PreparedScan(task, scopeSourceName);
    }

    private void runAsyncScan(Long taskId, Long expectedScopeSourceId) {
        try {
            dedupFunnelExecutor.executeTask(taskId, expectedScopeSourceId, dedupProperties.toExecutionOptions());
        } catch (RuntimeException | Error ex) {
            log.error("异步查重任务执行异常: taskId={}, errorType={}", taskId, ex.getClass().getSimpleName());
            markTaskFailedSafely(taskId, UNEXPECTED_EXECUTION_MESSAGE);
            if (ex instanceof Error error) {
                throw error;
            }
        } finally {
            activeTaskId.compareAndSet(taskId, null);
        }
    }

    private void markTaskFailedSafely(Long taskId, String errorMessage) {
        try {
            dedupTaskMapper.markFailedPreservingMetrics(taskId, errorMessage, nowMicros());
        } catch (RuntimeException ex) {
            log.warn("标记查重任务失败终态时异常: taskId={}, errorType={}", taskId, ex.getClass().getSimpleName());
        }
    }

    private Map<Long, String> loadSourceNames(List<DedupTask> tasks) {
        Set<Long> sourceIds = new LinkedHashSet<>();
        for (DedupTask task : tasks) {
            if (task.getScopeSourceId() != null) {
                sourceIds.add(task.getScopeSourceId());
            }
        }
        if (sourceIds.isEmpty()) {
            return Map.of();
        }
        List<StorageSource> sources = storageSourceMapper.selectByIds(sourceIds);
        if (sources == null || sources.isEmpty()) {
            return Map.of();
        }
        Map<Long, String> sourceNameMap = HashMap.newHashMap(sources.size());
        for (StorageSource source : sources) {
            if (source.getId() != null) {
                sourceNameMap.put(source.getId(), source.getName());
            }
        }
        return sourceNameMap;
    }

    private Instant nowMicros() {
        return Instant.now().truncatedTo(ChronoUnit.MICROS);
    }

    /**
     * 短事务内准备完毕的运行中查重任务与可选存储源显示名
     *
     * @param task            已持久化任务实体
     * @param scopeSourceName 存储源显示名
     */
    private record PreparedScan(DedupTask task, String scopeSourceName) {
    }
}
