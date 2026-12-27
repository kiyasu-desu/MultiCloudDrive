package com.multiclouddrive.source.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.multiclouddrive.common.api.ErrorCode;
import com.multiclouddrive.common.exception.BusinessException;
import com.multiclouddrive.config.SourceProbeProperties;
import com.multiclouddrive.config.StorageHealthSchedulingConfig;
import com.multiclouddrive.source.dto.StorageProbeResponse;
import com.multiclouddrive.source.dto.StorageSourceSaveRequest;
import com.multiclouddrive.source.entity.StorageHealthLog;
import com.multiclouddrive.source.entity.StorageSource;
import com.multiclouddrive.source.mapper.StorageHealthLogMapper;
import com.multiclouddrive.source.mapper.StorageSourceMapper;
import com.multiclouddrive.source.service.StorageHealthService;
import com.multiclouddrive.source.service.StorageSourceService;
import com.multiclouddrive.storage.StorageAdapter;
import com.multiclouddrive.storage.StorageAdapterFactory;
import com.multiclouddrive.storage.StorageConfigCodec;
import com.multiclouddrive.storage.model.HealthStatus;
import com.multiclouddrive.storage.model.StorageConfig;
import com.multiclouddrive.storage.model.StorageProbeResult;
import com.multiclouddrive.storage.model.StorageType;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.validation.ValidationAutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.scheduling.config.FixedDelayTask;
import org.springframework.scheduling.config.ScheduledTask;
import org.springframework.scheduling.config.ScheduledTaskHolder;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * {@link StorageHealthServiceImpl} 与探活调度配置单元测试
 */
@ExtendWith(MockitoExtension.class)
class StorageHealthServiceImplTest {

    /**
     * 测试存储源密文占位符
     */
    private static final String CIPHER_V1 = "v1:cipher-v1";

    /**
     * 测试存储源变更后密文占位符
     */
    private static final String CIPHER_V2 = "v1:cipher-v2";

    /**
     * 默认基准路径
     */
    private static final String BASE_PATH = "/archive";

    /**
     * 模拟存储源 Mapper
     */
    @Mock
    private StorageSourceMapper storageSourceMapper;

    /**
     * 模拟健康采样日志 Mapper
     */
    @Mock
    private StorageHealthLogMapper storageHealthLogMapper;

    /**
     * 模拟存储源管理服务
     */
    @Mock
    private StorageSourceService storageSourceService;

    /**
     * 模拟配置加解密编解码器
     */
    @Mock
    private StorageConfigCodec storageConfigCodec;

    /**
     * 模拟适配器工厂
     */
    @Mock
    private StorageAdapterFactory storageAdapterFactory;

    /**
     * 模拟具体存储适配器
     */
    @Mock
    private StorageAdapter storageAdapter;

    /**
     * 模拟编程式事务模板
     */
    @Mock
    private TransactionTemplate transactionTemplate;

    /**
     * 被测健康探活服务
     */
    private StorageHealthServiceImpl service;

    /**
     * 初始化 MyBatis-Plus 实体 Lambda 缓存，保证单测独立可运行
     */
    @BeforeAll
    static void initMybatisPlusTableInfo() {
        TableInfoHelper.initTableInfo(
            new MapperBuilderAssistant(new MybatisConfiguration(), ""),
            StorageSource.class
        );
    }

    /**
     * 初始化每个测试用例的依赖与事务模板默认直通行为
     */
    @BeforeEach
    void setUp() {
        SourceProbeProperties probeProperties = new SourceProbeProperties();
        service = new StorageHealthServiceImpl(
            storageSourceMapper,
            storageHealthLogMapper,
            storageSourceService,
            storageConfigCodec,
            storageAdapterFactory,
            probeProperties,
            transactionTemplate
        );
        lenient().when(transactionTemplate.execute(any())).thenAnswer(invocation -> {
            TransactionCallback<?> callback = invocation.getArgument(0);
            return callback.doInTransaction(new SimpleTransactionStatus());
        });
    }

    /**
     * 验证保存前预检不落库、不记录采样日志，且适配器抛出异常时安全降级为 OFFLINE
     */
    @Test
    void shouldTestConnectionWithoutPersistingAndHandleAdapterException() {
        StorageSourceSaveRequest request = new StorageSourceSaveRequest(
            null, "S3", BASE_PATH, null, 1024L,
            "http://localhost:9000", "us-east-1", "demo",
            null, null, Boolean.TRUE, null, null
        );
        StorageConfig tempConfig = buildConfig(null, StorageType.S3);
        when(storageSourceService.resolveValidatedConfig(request, 1L)).thenReturn(tempConfig);
        when(storageAdapterFactory.getAdapter(StorageType.S3)).thenReturn(storageAdapter);
        when(storageAdapter.probe(tempConfig))
            .thenReturn(StorageProbeResult.online(22L, 4096L, 512L, "ok"))
            .thenThrow(new IllegalStateException("internal-secret-detail"));

        StorageProbeResponse okResp = service.testConnection(request, 1L);
        assertThat(okResp.sourceId()).isEqualTo(1L);
        assertThat(okResp.reachable()).isTrue();
        assertThat(okResp.probeStatus()).isEqualTo(HealthStatus.ONLINE);
        assertThat(okResp.sourceHealthStatus()).isEqualTo(HealthStatus.ONLINE);
        assertThat(okResp.latencyMs()).isEqualTo(22L);
        assertThat(okResp.totalBytes()).isEqualTo(4096L);
        assertThat(okResp.usedBytes()).isEqualTo(512L);

        StorageProbeResponse errResp = service.testConnection(request, 1L);
        assertThat(errResp.reachable()).isFalse();
        assertThat(errResp.probeStatus()).isEqualTo(HealthStatus.OFFLINE);
        assertThat(errResp.sourceHealthStatus()).isEqualTo(HealthStatus.OFFLINE);
        assertThat(errResp.totalBytes()).isNull();
        assertThat(errResp.usedBytes()).isNull();
        assertThat(errResp.message()).doesNotContain("internal-secret-detail");

        verifyNoInteractions(storageSourceMapper, storageHealthLogMapper);
    }

    /**
     * 验证预检时不可达/矛盾结果置空容量字段，可达时的负容量值被钳制为零
     */
    @Test
    void shouldNormalizeCapacityFieldsInTestConnection() {
        StorageSourceSaveRequest request = new StorageSourceSaveRequest(
            null, "LOCAL", BASE_PATH, null, null,
            null, null, null, null, null, null, null, null
        );
        StorageConfig tempConfig = buildConfig(null, StorageType.LOCAL);
        when(storageSourceService.resolveValidatedConfig(request, null)).thenReturn(tempConfig);
        when(storageAdapterFactory.getAdapter(StorageType.LOCAL)).thenReturn(storageAdapter);
        when(storageAdapter.probe(tempConfig))
            .thenReturn(new StorageProbeResult(Boolean.TRUE, HealthStatus.OFFLINE, 12L, 500L, 100L, "conflict"))
            .thenReturn(StorageProbeResult.online(15L, -100L, -50L, "negative"));

        StorageProbeResponse conflictResp = service.testConnection(request, null);
        assertThat(conflictResp.sourceId()).isNull();
        assertThat(conflictResp.reachable()).isFalse();
        assertThat(conflictResp.probeStatus()).isEqualTo(HealthStatus.OFFLINE);
        assertThat(conflictResp.totalBytes()).isNull();
        assertThat(conflictResp.usedBytes()).isNull();

        StorageProbeResponse clampedResp = service.testConnection(request, null);
        assertThat(clampedResp.reachable()).isTrue();
        assertThat(clampedResp.totalBytes()).isZero();
        assertThat(clampedResp.usedBytes()).isZero();
    }

    /**
     * 验证未验证首探失败直达离线、在线连续失败先降级后离线，以及恢复后回到在线的状态流转
     */
    @Test
    void shouldTransitionHealthStatusAcrossInitialAndConsecutiveFailures() {
        StorageSource source = buildSource(1L, StorageType.LOCAL, HealthStatus.UNVERIFIED, CIPHER_V1, 2000L, 300L);
        StorageConfig config = buildConfig(1L, StorageType.LOCAL);
        when(storageSourceMapper.selectById(1L)).thenReturn(source);
        when(storageSourceMapper.selectByIdForUpdate(1L)).thenReturn(source);
        when(storageConfigCodec.decryptConfig(1L, StorageType.LOCAL, BASE_PATH, CIPHER_V1)).thenReturn(config);
        when(storageAdapterFactory.getAdapter(StorageType.LOCAL)).thenReturn(storageAdapter);
        when(storageSourceMapper.update(isNull(), any())).thenReturn(1);

        when(storageAdapter.probe(config)).thenReturn(StorageProbeResult.offline(15L, "down"));
        StorageProbeResponse firstFail = service.probeSource(1L);
        assertThat(firstFail.probeStatus()).isEqualTo(HealthStatus.OFFLINE);
        assertThat(firstFail.sourceHealthStatus()).isEqualTo(HealthStatus.OFFLINE);
        assertThat(firstFail.totalBytes()).isEqualTo(2000L);
        assertThat(firstFail.usedBytes()).isEqualTo(300L);

        source.setHealthStatus(HealthStatus.ONLINE);
        when(storageHealthLogMapper.selectRecentBySourceId(1L, 1))
            .thenReturn(List.of(buildLog(HealthStatus.ONLINE)));
        StorageProbeResponse degradeResp = service.probeSource(1L);
        assertThat(degradeResp.probeStatus()).isEqualTo(HealthStatus.OFFLINE);
        assertThat(degradeResp.sourceHealthStatus()).isEqualTo(HealthStatus.DEGRADED);

        source.setHealthStatus(HealthStatus.DEGRADED);
        when(storageHealthLogMapper.selectRecentBySourceId(1L, 1))
            .thenReturn(List.of(buildLog(HealthStatus.OFFLINE)));
        StorageProbeResponse offlineResp = service.probeSource(1L);
        assertThat(offlineResp.probeStatus()).isEqualTo(HealthStatus.OFFLINE);
        assertThat(offlineResp.sourceHealthStatus()).isEqualTo(HealthStatus.OFFLINE);

        source.setHealthStatus(HealthStatus.OFFLINE);
        when(storageAdapter.probe(config)).thenReturn(StorageProbeResult.online(18L, 3000L, 400L, "up"));
        StorageProbeResponse recoverResp = service.probeSource(1L);
        assertThat(recoverResp.probeStatus()).isEqualTo(HealthStatus.ONLINE);
        assertThat(recoverResp.sourceHealthStatus()).isEqualTo(HealthStatus.ONLINE);
        assertThat(recoverResp.totalBytes()).isEqualTo(3000L);
        assertThat(recoverResp.usedBytes()).isEqualTo(400L);

        verify(storageHealthLogMapper, times(4)).insert(any(StorageHealthLog.class));
    }

    /**
     * 验证连续失败阈值边界（1）与高延迟 DEGRADED 后连续失败的状态机流转
     */
    @Test
    void shouldHandleThresholdOneAndDegradedToOfflineTransitions() {
        SourceProbeProperties singleFailureProps = new SourceProbeProperties();
        singleFailureProps.setConsecutiveFailureThreshold(1);
        StorageHealthServiceImpl singleFailureService = new StorageHealthServiceImpl(
            storageSourceMapper,
            storageHealthLogMapper,
            storageSourceService,
            storageConfigCodec,
            storageAdapterFactory,
            singleFailureProps,
            transactionTemplate
        );

        StorageSource singleSource = buildSource(21L, StorageType.LOCAL, HealthStatus.ONLINE, CIPHER_V1, 100L, 10L);
        StorageConfig singleConfig = buildConfig(21L, StorageType.LOCAL);
        when(storageSourceMapper.selectById(21L)).thenReturn(singleSource);
        when(storageSourceMapper.selectByIdForUpdate(21L)).thenReturn(singleSource);
        when(storageConfigCodec.decryptConfig(21L, StorageType.LOCAL, BASE_PATH, CIPHER_V1)).thenReturn(singleConfig);
        when(storageAdapterFactory.getAdapter(StorageType.LOCAL)).thenReturn(storageAdapter);
        when(storageAdapter.probe(singleConfig)).thenReturn(StorageProbeResult.offline(10L, "down"));
        when(storageSourceMapper.update(isNull(), any())).thenReturn(1);

        StorageProbeResponse immediateOffline = singleFailureService.probeSource(21L);
        assertThat(immediateOffline.sourceHealthStatus()).isEqualTo(HealthStatus.OFFLINE);

        StorageSource degradedSource = buildSource(22L, StorageType.LOCAL, HealthStatus.DEGRADED, CIPHER_V1, 100L, 10L);
        StorageConfig degradedConfig = buildConfig(22L, StorageType.LOCAL);
        when(storageSourceMapper.selectById(22L)).thenReturn(degradedSource);
        when(storageSourceMapper.selectByIdForUpdate(22L)).thenReturn(degradedSource);
        when(storageConfigCodec.decryptConfig(22L, StorageType.LOCAL, BASE_PATH, CIPHER_V1)).thenReturn(degradedConfig);
        when(storageAdapter.probe(degradedConfig)).thenReturn(StorageProbeResult.offline(10L, "down"));
        when(storageHealthLogMapper.selectRecentBySourceId(22L, 1))
            .thenReturn(List.of(buildLog(HealthStatus.DEGRADED)));

        StorageProbeResponse stillDegraded = service.probeSource(22L);
        assertThat(stillDegraded.sourceHealthStatus()).isEqualTo(HealthStatus.DEGRADED);

        when(storageHealthLogMapper.selectRecentBySourceId(22L, 1))
            .thenReturn(List.of(buildLog(HealthStatus.OFFLINE)));
        StorageProbeResponse nowOffline = service.probeSource(22L);
        assertThat(nowOffline.sourceHealthStatus()).isEqualTo(HealthStatus.OFFLINE);
    }

    /**
     * 验证适配器未上报已用容量时自动回退汇总已纳管文件字节数
     */
    @Test
    void shouldFallbackUsedBytesToManagedFilesWhenAdapterReturnsNull() {
        StorageSource source = buildSource(2L, StorageType.S3, HealthStatus.UNVERIFIED, CIPHER_V1, 5000L, 0L);
        StorageConfig config = buildConfig(2L, StorageType.S3);
        when(storageSourceMapper.selectById(2L)).thenReturn(source);
        when(storageSourceMapper.selectByIdForUpdate(2L)).thenReturn(source);
        when(storageConfigCodec.decryptConfig(2L, StorageType.S3, BASE_PATH, CIPHER_V1)).thenReturn(config);
        when(storageAdapterFactory.getAdapter(StorageType.S3)).thenReturn(storageAdapter);
        when(storageAdapter.probe(config)).thenReturn(StorageProbeResult.online(30L, 5000L, null, "ok"));
        when(storageSourceMapper.sumManagedFileBytes(2L)).thenReturn(1234L);
        when(storageSourceMapper.update(isNull(), any())).thenReturn(1);

        StorageProbeResponse resp = service.probeSource(2L);
        assertThat(resp.usedBytes()).isEqualTo(1234L);

        ArgumentCaptor<StorageHealthLog> captor = ArgumentCaptor.forClass(StorageHealthLog.class);
        verify(storageHealthLogMapper).insert(captor.capture());
        assertThat(captor.getValue().getUsedBytes()).isEqualTo(1234L);
    }

    /**
     * 验证非法 ID、缺失源、停用源及探活期间并发变更均被拦截且不写采样日志
     */
    @Test
    void shouldRejectDisabledOrConcurrentlyChangedSourceWithoutLogging() {
        assertErrorCode(() -> service.probeSource(0L), ErrorCode.BAD_REQUEST);

        when(storageSourceMapper.selectById(99L)).thenReturn(null);
        assertErrorCode(() -> service.probeSource(99L), ErrorCode.NOT_FOUND);

        StorageSource disabled = buildSource(3L, StorageType.LOCAL, HealthStatus.DISABLED, CIPHER_V1, 0L, 0L);
        when(storageSourceMapper.selectById(3L)).thenReturn(disabled);
        assertErrorCode(() -> service.probeSource(3L), ErrorCode.CONFLICT);
        verifyNoInteractions(storageAdapterFactory);

        StorageSource before = buildSource(4L, StorageType.S3, HealthStatus.ONLINE, CIPHER_V1, 100L, 10L);
        StorageSource changed = buildSource(4L, StorageType.S3, HealthStatus.ONLINE, CIPHER_V2, 100L, 10L);
        StorageConfig config = buildConfig(4L, StorageType.S3);
        when(storageSourceMapper.selectById(4L)).thenReturn(before);
        when(storageSourceMapper.selectByIdForUpdate(4L)).thenReturn(changed);
        when(storageConfigCodec.decryptConfig(4L, StorageType.S3, BASE_PATH, CIPHER_V1)).thenReturn(config);
        when(storageAdapterFactory.getAdapter(StorageType.S3)).thenReturn(storageAdapter);
        when(storageAdapter.probe(config)).thenReturn(StorageProbeResult.online(10L, 100L, 10L, "ok"));
        assertErrorCode(() -> service.probeSource(4L), ErrorCode.CONFLICT);

        StorageSource stable = buildSource(5L, StorageType.S3, HealthStatus.ONLINE, CIPHER_V1, 100L, 10L);
        StorageConfig stableConfig = buildConfig(5L, StorageType.S3);
        when(storageSourceMapper.selectById(5L)).thenReturn(stable);
        when(storageSourceMapper.selectByIdForUpdate(5L)).thenReturn(stable);
        when(storageConfigCodec.decryptConfig(5L, StorageType.S3, BASE_PATH, CIPHER_V1)).thenReturn(stableConfig);
        when(storageAdapter.probe(stableConfig)).thenReturn(StorageProbeResult.online(10L, 100L, 10L, "ok"));
        when(storageSourceMapper.update(isNull(), any())).thenReturn(0);
        assertErrorCode(() -> service.probeSource(5L), ErrorCode.CONFLICT);

        verify(storageHealthLogMapper, never()).insert(any(StorageHealthLog.class));
    }

    /**
     * 验证手动探活在途时定时巡检跳过同源，且并发状态推进、时间戳倒流与停用再启用 ABA 均被拦截
     *
     * @throws InterruptedException 线程等待中断异常
     */
    @Test
    void shouldSkipInFlightManualProbeAndRejectStaleOrAbaResults() throws InterruptedException {
        StorageSource source = buildSource(30L, StorageType.LOCAL, HealthStatus.ONLINE, CIPHER_V1, 100L, 10L);
        StorageConfig config = buildConfig(30L, StorageType.LOCAL);
        CountDownLatch enteredProbe = new CountDownLatch(1);
        CountDownLatch releaseProbe = new CountDownLatch(1);
        AtomicReference<Throwable> manualError = new AtomicReference<>();
        AtomicReference<StorageProbeResponse> manualResult = new AtomicReference<>();

        when(storageSourceMapper.selectById(30L)).thenReturn(source);
        when(storageSourceMapper.selectByIdForUpdate(30L)).thenReturn(source);
        when(storageSourceMapper.selectList(any())).thenReturn(List.of(source));
        when(storageConfigCodec.decryptConfig(30L, StorageType.LOCAL, BASE_PATH, CIPHER_V1)).thenReturn(config);
        when(storageAdapterFactory.getAdapter(StorageType.LOCAL)).thenReturn(storageAdapter);
        when(storageAdapter.probe(config)).thenAnswer(invocation -> {
            enteredProbe.countDown();
            releaseProbe.await(3, TimeUnit.SECONDS);
            return StorageProbeResult.online(12L, 100L, 20L, "ok");
        });
        when(storageSourceMapper.update(isNull(), any())).thenReturn(1);

        Thread manualThread = new Thread(() -> {
            try {
                manualResult.set(service.probeSource(30L));
            } catch (Throwable ex) {
                manualError.set(ex);
            }
        }, "test-manual-probe");
        manualThread.start();
        try {
            assertThat(enteredProbe.await(3, TimeUnit.SECONDS)).isTrue();
            int scheduledCount = service.probeAllEnabledSources();
            assertThat(scheduledCount).isZero();
        } finally {
            releaseProbe.countDown();
            manualThread.join(3000L);
        }
        assertThat(manualError.get()).isNull();
        assertThat(manualResult.get()).isNotNull();
        verify(storageAdapter, times(1)).probe(config);
        verify(storageHealthLogMapper, times(1)).insert(any(StorageHealthLog.class));

        Instant baseTime = Instant.now().minusSeconds(10).truncatedTo(ChronoUnit.MICROS);
        StorageSource snap = buildSource(31L, StorageType.LOCAL, HealthStatus.ONLINE, CIPHER_V1, 100L, 10L);
        snap.setLastProbedAt(baseTime);
        snap.setUpdatedAt(baseTime);

        StorageSource newerProbed = buildSource(31L, StorageType.LOCAL, HealthStatus.ONLINE, CIPHER_V1, 100L, 10L);
        newerProbed.setLastProbedAt(baseTime.plusSeconds(5));
        newerProbed.setUpdatedAt(baseTime.plusSeconds(5));

        StorageSource abaReEnabled = buildSource(31L, StorageType.LOCAL, HealthStatus.UNVERIFIED, CIPHER_V1, 100L, 10L);
        abaReEnabled.setLastProbedAt(baseTime);
        abaReEnabled.setUpdatedAt(baseTime.plusSeconds(6));

        StorageSource futureTimestamp = buildSource(31L, StorageType.LOCAL, HealthStatus.ONLINE, CIPHER_V1, 100L, 10L);
        futureTimestamp.setLastProbedAt(Instant.now().plusSeconds(60).truncatedTo(ChronoUnit.MICROS));
        futureTimestamp.setUpdatedAt(baseTime);

        StorageConfig staleConfig = buildConfig(31L, StorageType.LOCAL);
        when(storageSourceMapper.selectById(31L)).thenReturn(snap);
        when(storageConfigCodec.decryptConfig(31L, StorageType.LOCAL, BASE_PATH, CIPHER_V1)).thenReturn(staleConfig);
        when(storageAdapter.probe(staleConfig)).thenReturn(StorageProbeResult.offline(10L, "stale"));

        when(storageSourceMapper.selectByIdForUpdate(31L)).thenReturn(newerProbed);
        assertErrorCode(() -> service.probeSource(31L), ErrorCode.CONFLICT);

        when(storageSourceMapper.selectByIdForUpdate(31L)).thenReturn(abaReEnabled);
        assertErrorCode(() -> service.probeSource(31L), ErrorCode.CONFLICT);

        when(storageSourceMapper.selectByIdForUpdate(31L)).thenReturn(futureTimestamp);
        assertErrorCode(() -> service.probeSource(31L), ErrorCode.CONFLICT);

        verify(storageHealthLogMapper, times(1)).insert(any(StorageHealthLog.class));
    }

    /**
     * 验证定时批量巡检时单源异常或并发停用相互隔离且不中断其余存储源探活
     */
    @Test
    void shouldIsolateFailuresAndSkipConcurrentChangesInScheduledSweep() {
        StorageSource okSource = buildSource(10L, StorageType.LOCAL, HealthStatus.ONLINE, CIPHER_V1, 100L, 10L);
        StorageSource badDecrypt = buildSource(11L, StorageType.S3, HealthStatus.ONLINE, CIPHER_V1, 100L, 10L);
        StorageSource turnedDisabled = buildSource(12L, StorageType.LOCAL, HealthStatus.ONLINE, CIPHER_V1, 100L, 10L);
        StorageSource disabledSnapshot = buildSource(12L, StorageType.LOCAL, HealthStatus.DISABLED, CIPHER_V1, 100L, 10L);
        when(storageSourceMapper.selectList(any())).thenReturn(List.of(okSource, badDecrypt, turnedDisabled));

        when(storageSourceMapper.selectById(10L)).thenReturn(okSource);
        when(storageSourceMapper.selectByIdForUpdate(10L)).thenReturn(okSource);
        when(storageSourceMapper.selectById(11L)).thenReturn(badDecrypt);
        when(storageSourceMapper.selectById(12L)).thenReturn(turnedDisabled);
        when(storageSourceMapper.selectByIdForUpdate(12L)).thenReturn(disabledSnapshot);

        StorageConfig okConfig = buildConfig(10L, StorageType.LOCAL);
        StorageConfig thirdConfig = buildConfig(12L, StorageType.LOCAL);
        when(storageConfigCodec.decryptConfig(10L, StorageType.LOCAL, BASE_PATH, CIPHER_V1)).thenReturn(okConfig);
        when(storageConfigCodec.decryptConfig(11L, StorageType.S3, BASE_PATH, CIPHER_V1))
            .thenThrow(new IllegalStateException("decrypt-boom"));
        when(storageConfigCodec.decryptConfig(12L, StorageType.LOCAL, BASE_PATH, CIPHER_V1)).thenReturn(thirdConfig);
        when(storageAdapterFactory.getAdapter(StorageType.LOCAL)).thenReturn(storageAdapter);
        when(storageAdapter.probe(okConfig)).thenReturn(StorageProbeResult.online(12L, 100L, 20L, "ok"));
        when(storageAdapter.probe(thirdConfig)).thenReturn(StorageProbeResult.online(12L, 100L, 20L, "ok"));
        when(storageSourceMapper.update(isNull(), any())).thenReturn(1);

        int count = service.probeAllEnabledSources();
        assertThat(count).isEqualTo(1);
        verify(storageHealthLogMapper, times(1)).insert(any(StorageHealthLog.class));
    }

    /**
     * 验证定时巡检期间检测到线程中断时放弃落库并提前终止本轮巡检
     */
    @Test
    void shouldAbortScheduledSweepAndSkipPersistenceWhenInterrupted() {
        StorageSource first = buildSource(40L, StorageType.LOCAL, HealthStatus.ONLINE, CIPHER_V1, 100L, 10L);
        StorageSource second = buildSource(41L, StorageType.LOCAL, HealthStatus.ONLINE, CIPHER_V1, 100L, 10L);
        StorageConfig firstConfig = buildConfig(40L, StorageType.LOCAL);
        when(storageSourceMapper.selectList(any())).thenReturn(List.of(first, second));
        when(storageSourceMapper.selectById(40L)).thenReturn(first);
        when(storageConfigCodec.decryptConfig(40L, StorageType.LOCAL, BASE_PATH, CIPHER_V1)).thenReturn(firstConfig);
        when(storageAdapterFactory.getAdapter(StorageType.LOCAL)).thenReturn(storageAdapter);
        when(storageAdapter.probe(firstConfig)).thenAnswer(invocation -> {
            Thread.currentThread().interrupt();
            return StorageProbeResult.offline(50L, "interrupted");
        });

        try {
            int count = service.probeAllEnabledSources();
            assertThat(count).isZero();
            verify(storageSourceMapper, never()).selectById(41L);
            verify(storageSourceMapper, never()).update(any(), any());
            verify(storageHealthLogMapper, never()).insert(any(StorageHealthLog.class));
        } finally {
            Thread.interrupted();
        }
    }

    /**
     * 验证健康采样日志查询支持默认条数、上限截断与非法参数拦截
     */
    @Test
    void shouldClampAndValidateListRecentLogs() {
        StorageSource source = buildSource(7L, StorageType.LOCAL, HealthStatus.ONLINE, CIPHER_V1, 100L, 10L);
        when(storageSourceMapper.selectById(7L)).thenReturn(source);
        when(storageHealthLogMapper.selectRecentBySourceId(eq(7L), any(Integer.class))).thenReturn(List.of());

        service.listRecentLogs(7L, null);
        verify(storageHealthLogMapper).selectRecentBySourceId(7L, SourceProbeProperties.DEFAULT_LOG_LIMIT);

        service.listRecentLogs(7L, 999);
        verify(storageHealthLogMapper).selectRecentBySourceId(7L, SourceProbeProperties.DEFAULT_MAX_LOG_LIMIT);

        assertErrorCode(() -> service.listRecentLogs(7L, 0), ErrorCode.BAD_REQUEST);

        when(storageSourceMapper.selectById(88L)).thenReturn(null);
        assertErrorCode(() -> service.listRecentLogs(88L, 10), ErrorCode.NOT_FOUND);
    }

    /**
     * 验证探活配置属性绑定校验与定时调度开关条件生效
     */
    @Test
    void shouldBindProbePropertiesAndToggleSchedulingConfig() {
        ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(ValidationAutoConfiguration.class))
            .withUserConfiguration(TestProbePropertiesConfig.class, StorageHealthSchedulingConfig.class)
            .withBean(StorageHealthService.class, () -> mock(StorageHealthService.class));

        runner.withPropertyValues(
                "mcd.source.probe.enabled=true",
                "mcd.source.probe.pool-size=2",
                "mcd.source.probe.intervalMs=60000",
                "mcd.source.probe.initialDelayMs=10000"
            )
            .run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context).hasSingleBean(StorageHealthSchedulingConfig.class);
                ThreadPoolTaskScheduler scheduler = context.getBean(ThreadPoolTaskScheduler.class);
                assertThat(scheduler.getThreadNamePrefix()).isEqualTo("mcd-source-probe-");
                assertThat(scheduler.getScheduledExecutor()).isNotNull();

                List<FixedDelayTask> fixedDelayTasks = context.getBeansOfType(ScheduledTaskHolder.class).values()
                    .stream()
                    .flatMap(holder -> holder.getScheduledTasks().stream())
                    .map(ScheduledTask::getTask)
                    .filter(FixedDelayTask.class::isInstance)
                    .map(FixedDelayTask.class::cast)
                    .toList();
                assertThat(fixedDelayTasks).hasSize(1);
                assertThat(fixedDelayTasks.getFirst().getIntervalDuration()).isEqualTo(Duration.ofMillis(60_000L));
                assertThat(fixedDelayTasks.getFirst().getInitialDelayDuration()).isEqualTo(Duration.ofMillis(10_000L));
            });

        runner.withPropertyValues("mcd.source.probe.enabled=false")
            .run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context).doesNotHaveBean(StorageHealthSchedulingConfig.class);
            });

        runner.withPropertyValues("mcd.source.probe.interval-ms=1000")
            .run(context -> assertThat(context).hasFailed());
    }

    private void assertErrorCode(org.assertj.core.api.ThrowableAssert.ThrowingCallable call, ErrorCode expected) {
        assertThatThrownBy(call)
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(expected);
    }

    private StorageSource buildSource(
        Long id,
        StorageType type,
        HealthStatus status,
        String cipher,
        long totalBytes,
        long usedBytes
    ) {
        StorageSource source = new StorageSource();
        source.setId(id);
        source.setName("source-" + id);
        source.setSourceType(type);
        source.setBasePath(BASE_PATH);
        source.setEncryptedConfig(cipher);
        source.setTotalBytes(totalBytes);
        source.setUsedBytes(usedBytes);
        source.setPriorityWeight(50);
        source.setHealthStatus(status);
        return source;
    }

    private StorageConfig buildConfig(Long sourceId, StorageType type) {
        return StorageConfig.builder()
            .sourceId(sourceId)
            .sourceType(type)
            .basePath(BASE_PATH)
            .build();
    }

    private StorageHealthLog buildLog(HealthStatus status) {
        StorageHealthLog logItem = new StorageHealthLog();
        logItem.setProbeStatus(status);
        logItem.setLatencyMs(10);
        logItem.setUsedBytes(10L);
        logItem.setSampledAt(Instant.now());
        return logItem;
    }

    /**
     * 仅用于测试上下文启用 {@link SourceProbeProperties} 绑定的配置类
     */
    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(SourceProbeProperties.class)
    static class TestProbePropertiesConfig {
    }
}
