package com.multiclouddrive.vfs.service.impl;

import com.multiclouddrive.common.api.ErrorCode;
import com.multiclouddrive.common.exception.BusinessException;
import com.multiclouddrive.config.VfsRouterProperties;
import com.multiclouddrive.source.entity.StorageSource;
import com.multiclouddrive.source.mapper.StorageSourceMapper;
import com.multiclouddrive.storage.model.HealthStatus;
import com.multiclouddrive.storage.model.StorageType;
import com.multiclouddrive.vfs.model.RouteDecision;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * {@link StorageRouterServiceImpl} 与 {@link VfsRouterProperties} 单元测试
 */
@ExtendWith(MockitoExtension.class)
class StorageRouterServiceImplTest {

    /**
     * 10 GiB 测试文件字节数
     */
    private static final long TEN_GIB_BYTES = 10L * 1024L * 1024L * 1024L;

    /**
     * 存储源 Mapper 模拟对象
     */
    @Mock
    private StorageSourceMapper storageSourceMapper;

    /**
     * 路由配置属性
     */
    private VfsRouterProperties routerProperties;

    /**
     * 被测智能写入路由服务
     */
    private StorageRouterServiceImpl routerService;

    /**
     * 初始化默认权重配置与被测服务实例
     */
    @BeforeEach
    void setUp() {
        routerProperties = new VfsRouterProperties();
        routerService = new StorageRouterServiceImpl(storageSourceMapper, routerProperties);
    }

    /**
     * 验证默认权重下多在线存储源的评分公式精确性与自动择优结果
     */
    @Test
    void shouldSelectHighestScoredOnlineSourceWithExactFormula() {
        // S1: R=0.2 (0.10), P=40 (0.12), L=1000ms (0.10) => 0.32
        StorageSource source1 = source(1L, "s1", HealthStatus.ONLINE, 1_000L, 800L, 40, 1_000);
        // S2: R=0.8 (0.40), P=70 (0.21), L=400ms (0.16) => 0.77
        StorageSource source2 = source(2L, "s2", HealthStatus.ONLINE, 1_000L, 200L, 70, 400);
        // S3: R=0.5 (0.25), P=100 (0.30), L=0ms (0.20) => 0.75
        StorageSource source3 = source(3L, "s3", HealthStatus.ONLINE, 1_000L, 500L, 100, 0);

        when(storageSourceMapper.selectList(any())).thenReturn(List.of(source1, source2, source3));

        RouteDecision decision = routerService.selectTargetSource(100L, null);

        assertThat(decision.storageSource().getId()).isEqualTo(2L);
        assertThat(decision.routeScore()).isEqualTo(0.77d);
        assertThat(decision.capacityRatio()).isEqualTo(0.8d);
        assertThat(decision.effectiveLatencyMs()).isEqualTo(400);
        assertThat(decision.autoSelected()).isTrue();
        assertThat(decision.candidateCount()).isEqualTo(3);
        assertThat(routerService.calculateRouteScore(source1)).isEqualTo(0.32d);
        assertThat(routerService.calculateRouteScore(source3)).isEqualTo(0.75d);
    }

    /**
     * 验证未知容量取中性比例 0.5、空延迟回退 500ms 及超基准延迟截断为 0 分
     */
    @Test
    void shouldHandleUnknownCapacityNullLatencyAndOverBaselineLatency() {
        // total=0 => R=0.5 (0.25), P=50 (0.15), L=null->500ms (0.15) => 0.55
        StorageSource unknownSource = source(1L, "s3-unbounded", HealthStatus.ONLINE, 0L, 1_000L, 50, null);
        // total=1000, used=400 => R=0.6 (0.30), P=80 (0.24), L=5000ms->0 (0.00) => 0.54
        StorageSource slowSource = source(2L, "webdav-slow", HealthStatus.ONLINE, 1_000L, 400L, 80, 5_000);

        when(storageSourceMapper.selectList(any())).thenReturn(List.of(unknownSource, slowSource));

        RouteDecision decision = routerService.selectTargetSource(TEN_GIB_BYTES, null);

        assertThat(decision.storageSource().getId()).isEqualTo(1L);
        assertThat(decision.routeScore()).isEqualTo(0.55d);
        assertThat(decision.capacityRatio()).isEqualTo(0.5d);
        assertThat(decision.effectiveLatencyMs()).isEqualTo(500);
        assertThat(decision.candidateCount()).isEqualTo(1);
        assertThat(routerService.calculateRouteScore(slowSource)).isEqualTo(0.54d);
    }

    /**
     * 验证自动路由仅保留 ONLINE 且剩余容量恰好大于等于文件大小的候选节点
     */
    @Test
    void shouldFilterNonOnlineAndInsufficientCapacitySourcesInAutoMode() {
        StorageSource onlineInsufficient = source(1L, "full-soon", HealthStatus.ONLINE, 1_000L, 801L, 100, 10);
        StorageSource onlineExactFit = source(2L, "exact-fit", HealthStatus.ONLINE, 1_000L, 800L, 50, 500);
        StorageSource degraded = source(3L, "degraded", HealthStatus.DEGRADED, 10_000L, 0L, 100, 10);
        StorageSource offline = source(4L, "offline", HealthStatus.OFFLINE, 10_000L, 0L, 100, 10);
        StorageSource disabled = source(5L, "disabled", HealthStatus.DISABLED, 10_000L, 0L, 100, 10);
        StorageSource unverified = source(6L, "unverified", HealthStatus.UNVERIFIED, 10_000L, 0L, 100, 10);

        when(storageSourceMapper.selectList(any()))
            .thenReturn(List.of(onlineInsufficient, onlineExactFit, degraded, offline, disabled, unverified));

        RouteDecision decision = routerService.selectTargetSource(200L, null);

        assertThat(decision.storageSource().getId()).isEqualTo(2L);
        assertThat(decision.candidateCount()).isEqualTo(1);
        assertThat(decision.autoSelected()).isTrue();
    }

    /**
     * 验证同分决胜优先级：权重高者胜（含 IEEE-754 浮点尾差边界同分场景）
     */
    @Test
    void shouldBreakScoreTieByHigherPriorityWeightIgnoringFloatingPointNoise() {
        // 0.5*0.4 + 0.3*0.5 + 0.2*0.5 = 0.45000000000000007 (IEEE-754)
        StorageSource lowerPriority = source(1L, "lower-weight", HealthStatus.ONLINE, 1_000L, 600L, 50, 1_000);
        // 0.5*0.5 + 0.3*0.6 + 0.2*0.1 = 0.45
        StorageSource higherPriority = source(2L, "higher-weight", HealthStatus.ONLINE, 1_000L, 500L, 60, 1_800);

        when(storageSourceMapper.selectList(any())).thenReturn(List.of(lowerPriority, higherPriority));

        RouteDecision decision = routerService.selectTargetSource(100L, null);

        assertThat(decision.routeScore()).isEqualTo(0.45d);
        assertThat(decision.storageSource().getId()).isEqualTo(2L);
    }

    /**
     * 验证同分且同权重时选择延迟更低的存储源
     */
    @Test
    void shouldBreakScoreAndWeightTieByLowerLatency() {
        // R=0.5 (0.25), P=50 (0.15), L=500ms (0.15) => 0.55
        StorageSource higherLatency = source(1L, "slow", HealthStatus.ONLINE, 1_000L, 500L, 50, 500);
        // R=0.4 (0.20), P=50 (0.15), L=0ms (0.20) => 0.55
        StorageSource lowerLatency = source(2L, "fast", HealthStatus.ONLINE, 1_000L, 600L, 50, 0);

        when(storageSourceMapper.selectList(any())).thenReturn(List.of(higherLatency, lowerLatency));

        RouteDecision decision = routerService.selectTargetSource(100L, null);

        assertThat(decision.routeScore()).isEqualTo(0.55d);
        assertThat(decision.storageSource().getId()).isEqualTo(2L);
    }

    /**
     * 验证同分、同权重、同延迟时按存储源 ID 升序确定性决胜（与查询返回顺序无关）
     */
    @Test
    void shouldBreakFullTieDeterministicallyByLowestId() {
        StorageSource largerId = source(20L, "id-20", HealthStatus.ONLINE, 1_000L, 500L, 50, 400);
        StorageSource smallerId = source(5L, "id-5", HealthStatus.ONLINE, 1_000L, 500L, 50, 400);

        when(storageSourceMapper.selectList(any())).thenReturn(List.of(largerId, smallerId));

        RouteDecision decision = routerService.selectTargetSource(100L, null);

        assertThat(decision.storageSource().getId()).isEqualTo(5L);
        assertThat(decision.candidateCount()).isEqualTo(2);
    }

    /**
     * 验证 0 字节文件在自动路由与显式指定源下（即便剩余容量为 0）均可合法放行
     */
    @Test
    void shouldAllowZeroByteFileEvenWhenSourceIsAtCapacity() {
        StorageSource fullOnline = source(7L, "full-but-online", HealthStatus.ONLINE, 1_000L, 1_000L, 50, 200);
        when(storageSourceMapper.selectList(any())).thenReturn(List.of(fullOnline));
        when(storageSourceMapper.selectById(7L)).thenReturn(fullOnline);

        RouteDecision autoDecision = routerService.selectTargetSource(0L, null);
        RouteDecision explicitDecision = routerService.selectTargetSource(0L, 7L);

        assertThat(autoDecision.storageSource().getId()).isEqualTo(7L);
        assertThat(autoDecision.capacityRatio()).isEqualTo(0.0d);
        assertThat(explicitDecision.storageSource().getId()).isEqualTo(7L);
        assertThat(explicitDecision.autoSelected()).isFalse();
        assertThat(explicitDecision.candidateCount()).isEqualTo(1);
    }

    /**
     * 验证显式指定 ONLINE 或 DEGRADED 存储源均允许写入
     */
    @Test
    void shouldAllowExplicitOnlineAndDegradedSources() {
        StorageSource online = source(1L, "online-src", HealthStatus.ONLINE, 1_000L, 200L, 50, 200);
        StorageSource degraded = source(2L, "degraded-src", HealthStatus.DEGRADED, 1_000L, 200L, 60, 1_600);
        when(storageSourceMapper.selectById(1L)).thenReturn(online);
        when(storageSourceMapper.selectById(2L)).thenReturn(degraded);

        RouteDecision onlineDecision = routerService.selectTargetSource(100L, 1L);
        RouteDecision degradedDecision = routerService.selectTargetSource(100L, 2L);

        assertThat(onlineDecision.autoSelected()).isFalse();
        assertThat(onlineDecision.candidateCount()).isEqualTo(1);
        assertThat(onlineDecision.storageSource().getId()).isEqualTo(1L);
        assertThat(degradedDecision.autoSelected()).isFalse();
        assertThat(degradedDecision.candidateCount()).isEqualTo(1);
        assertThat(degradedDecision.storageSource().getId()).isEqualTo(2L);
    }

    /**
     * 验证显式指定 OFFLINE、DISABLED、UNVERIFIED 或不存在存储源时按约定错误码拒绝
     */
    @Test
    void shouldRejectIneligibleOrMissingExplicitSource() {
        when(storageSourceMapper.selectById(99L)).thenReturn(null);
        when(storageSourceMapper.selectById(10L))
            .thenReturn(source(10L, "off", HealthStatus.OFFLINE, 1_000L, 0L, 50, 100));
        when(storageSourceMapper.selectById(11L))
            .thenReturn(source(11L, "dis", HealthStatus.DISABLED, 1_000L, 0L, 50, 100));
        when(storageSourceMapper.selectById(12L))
            .thenReturn(source(12L, "unv", HealthStatus.UNVERIFIED, 1_000L, 0L, 50, null));

        assertThatThrownBy(() -> routerService.selectTargetSource(10L, 99L))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(ErrorCode.NOT_FOUND);
        assertThatThrownBy(() -> routerService.selectTargetSource(10L, 10L))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(ErrorCode.STORAGE_UNAVAILABLE);
        assertThatThrownBy(() -> routerService.selectTargetSource(10L, 11L))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(ErrorCode.CONFLICT);
        assertThatThrownBy(() -> routerService.selectTargetSource(10L, 12L))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(ErrorCode.CONFLICT);
    }

    /**
     * 验证非法文件大小、非法存储源 ID、显式源容量不足、无在线源及全员容量不足异常处理
     */
    @Test
    void shouldRejectInvalidArgumentsAndCapacityExhaustion() {
        assertThatThrownBy(() -> routerService.selectTargetSource(-1L, null))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(ErrorCode.BAD_REQUEST);
        assertThatThrownBy(() -> routerService.selectTargetSource(10L, 0L))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(ErrorCode.BAD_REQUEST);
        verifyNoInteractions(storageSourceMapper);

        StorageSource smallSource = source(1L, "tiny", HealthStatus.ONLINE, 500L, 450L, 50, 100);
        when(storageSourceMapper.selectById(1L)).thenReturn(smallSource);
        assertThatThrownBy(() -> routerService.selectTargetSource(100L, 1L))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(ErrorCode.CONFLICT);

        when(storageSourceMapper.selectList(any())).thenReturn(List.of());
        assertThatThrownBy(() -> routerService.selectTargetSource(10L, null))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(ErrorCode.STORAGE_UNAVAILABLE);

        when(storageSourceMapper.selectList(any())).thenReturn(List.of(smallSource));
        assertThatThrownBy(() -> routerService.selectTargetSource(100L, null))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(ErrorCode.CONFLICT);
    }

    /**
     * 验证 {@link VfsRouterProperties} 默认配置合法且非法权重和/阈值会被 Bean Validation 拦截
     */
    @Test
    void shouldValidateRouterPropertiesConstraints() {
        try (ValidatorFactory factory = Validation.buildDefaultValidatorFactory()) {
            Validator validator = factory.getValidator();

            VfsRouterProperties valid = new VfsRouterProperties();
            assertThat(validator.validate(valid)).isEmpty();

            VfsRouterProperties badSum = new VfsRouterProperties();
            badSum.setCapacityWeight(0.6d);
            badSum.setPriorityWeight(0.3d);
            badSum.setLatencyWeight(0.2d);
            Set<ConstraintViolation<VfsRouterProperties>> sumViolations = validator.validate(badSum);
            assertThat(sumViolations)
                .extracting(ConstraintViolation::getMessage)
                .contains("路由评分三项权重之和必须等于 1.0");

            VfsRouterProperties badBaseline = new VfsRouterProperties();
            badBaseline.setLatencyBaselineMs(50);
            assertThat(validator.validate(badBaseline))
                .extracting(ConstraintViolation::getMessage)
                .contains("延迟归一化基准值不能小于 100 毫秒");

            VfsRouterProperties badRatio = new VfsRouterProperties();
            badRatio.setUnknownCapacityRatio(1.2d);
            assertThat(validator.validate(badRatio))
                .extracting(ConstraintViolation::getMessage)
                .contains("未知容量中性比例不能大于 1.0");
        }
    }

    private StorageSource source(
        Long id,
        String name,
        HealthStatus healthStatus,
        long totalBytes,
        long usedBytes,
        Integer priorityWeight,
        Integer lastLatencyMs
    ) {
        StorageSource source = new StorageSource();
        source.setId(id);
        source.setName(name);
        source.setSourceType(StorageType.LOCAL);
        source.setHealthStatus(healthStatus);
        source.setTotalBytes(totalBytes);
        source.setUsedBytes(usedBytes);
        source.setPriorityWeight(priorityWeight);
        source.setLastLatencyMs(lastLatencyMs);
        return source;
    }
}
