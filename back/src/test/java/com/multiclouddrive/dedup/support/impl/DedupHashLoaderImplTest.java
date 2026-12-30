package com.multiclouddrive.dedup.support.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.multiclouddrive.config.StorageProperties;
import com.multiclouddrive.dedup.model.HashLoadOutcome;
import com.multiclouddrive.dedup.model.HashLoadOutcome.Status;
import com.multiclouddrive.dedup.support.DedupHashLoader.LoadContext;
import com.multiclouddrive.dedup.support.DedupHashLoader.TargetObject;
import com.multiclouddrive.source.entity.StorageSource;
import com.multiclouddrive.source.mapper.StorageSourceMapper;
import com.multiclouddrive.storage.StorageAdapter;
import com.multiclouddrive.storage.StorageAdapterFactory;
import com.multiclouddrive.storage.StorageConfigCodec;
import com.multiclouddrive.storage.exception.StorageException;
import com.multiclouddrive.storage.model.HealthStatus;
import com.multiclouddrive.storage.model.StorageConfig;
import com.multiclouddrive.storage.model.StorageType;
import com.multiclouddrive.vfs.mapper.FileObjectMapper;
import com.multiclouddrive.vfs.support.FileHashSupport;
import com.multiclouddrive.vfs.support.FileHashSupport.FileHashResult;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.time.Instant;
import java.util.Arrays;
import java.util.Random;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * {@link DedupHashLoaderImpl} 单元测试（覆盖缓存复用、大小文件分层读取、篡改校验、降级与熔断隔离）
 */
@ExtendWith(MockitoExtension.class)
class DedupHashLoaderImplTest {

    /**
     * 测试存储源 ID
     */
    private static final long SOURCE_ID = 10L;

    /**
     * 测试物理对象 ID
     */
    private static final long FILE_OBJECT_ID = 100L;

    /**
     * 测试用敏感对象键（须确保不出现在告警消息中）
     */
    private static final String SECRET_OBJECT_KEY = "private/tenant-a/secret-file.bin";

    /**
     * 固定随机种子，确保测试可重复
     */
    private static final long RANDOM_SEED = 20261230L;

    /**
     * 物理文件对象表 Mapper Mock
     */
    @Mock
    private FileObjectMapper fileObjectMapper;

    /**
     * 存储源表 Mapper Mock
     */
    @Mock
    private StorageSourceMapper storageSourceMapper;

    /**
     * 配置编解码器 Mock
     */
    @Mock
    private StorageConfigCodec storageConfigCodec;

    /**
     * 存储适配器工厂 Mock
     */
    @Mock
    private StorageAdapterFactory storageAdapterFactory;

    /**
     * 存储适配器 Mock
     */
    @Mock
    private StorageAdapter storageAdapter;

    /**
     * 事务模板 Mock
     */
    @Mock
    private TransactionTemplate transactionTemplate;

    /**
     * 被测双哈希懒加载器实现
     */
    private DedupHashLoaderImpl loader;

    /**
     * 运行时存储配置测试夹具
     */
    private StorageConfig storageConfig;

    /**
     * 初始化 MyBatis-Plus 实体元数据，支持纯单测中构造 {@code LambdaUpdateWrapper}
     */
    @BeforeAll
    static void initMybatisPlusTableInfo() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), StorageSource.class);
    }

    @BeforeEach
    void setUp() {
        StorageProperties properties = new StorageProperties();
        properties.setBufferSizeBytes(16 * 1024);
        loader = new DedupHashLoaderImpl(
            fileObjectMapper,
            storageSourceMapper,
            storageConfigCodec,
            storageAdapterFactory,
            properties,
            transactionTemplate
        );
        storageConfig = StorageConfig.builder()
            .sourceId(SOURCE_ID)
            .sourceType(StorageType.LOCAL)
            .basePath("/mock-root")
            .build();
        lenient().doAnswer(invocation -> {
            Consumer<Object> action = invocation.getArgument(0);
            action.accept(null);
            return null;
        }).when(transactionTemplate).executeWithoutResult(any());
    }

    /**
     * 验证库内已有 {@code quick_hash} / {@code sha256} 时直接命中缓存，零 DB 查询与远端 I/O
     */
    @Test
    void shouldReturnCachedOutcomeWithoutRemoteIoWhenHashesAlreadyPresent() {
        LoadContext context = LoadContext.withDefaultThreshold();
        TargetObject target = new TargetObject(
            FILE_OBJECT_ID, SOURCE_ID, SECRET_OBJECT_KEY, 4096L, "cached-quick", "cached-sha"
        );

        HashLoadOutcome quickOutcome = loader.ensureQuickHash(target, context);
        HashLoadOutcome shaOutcome = loader.ensureSha256(target, context);

        assertThat(quickOutcome.status()).isEqualTo(Status.CACHED);
        assertThat(quickOutcome.fromCache()).isTrue();
        assertThat(quickOutcome.isSuccess()).isTrue();
        assertThat(quickOutcome.quickHash()).isEqualTo("cached-quick");
        assertThat(quickOutcome.sha256()).isEqualTo("cached-sha");
        assertThat(shaOutcome.status()).isEqualTo(Status.CACHED);
        assertThat(shaOutcome.fromCache()).isTrue();
        assertThat(shaOutcome.sha256()).isEqualTo("cached-sha");

        verifyNoInteractions(storageSourceMapper, storageConfigCodec, storageAdapterFactory, storageAdapter, fileObjectMapper);
    }

    /**
     * 验证不超过 8 KB 小文件（1B 与 8192B）在 L2 阶段仅执行一次 {@code openStream} 双算并关闭流
     *
     * @throws IOException 计算预期哈希异常
     */
    @Test
    void shouldSingleStreamDualHashSmallFilesAndPersistBothHashes() throws IOException {
        stubOnlineSource();
        LoadContext context = LoadContext.withDefaultThreshold();

        for (int size : new int[]{1, 8192}) {
            byte[] data = deterministicBytes(size, RANDOM_SEED + size);
            FileHashResult expected = FileHashSupport.computeDualHash(new ByteArrayInputStream(data));
            TrackingInputStream stream = new TrackingInputStream(data);
            when(storageAdapter.openStream(storageConfig, SECRET_OBJECT_KEY)).thenReturn(stream);

            TargetObject target = new TargetObject(FILE_OBJECT_ID + size, SOURCE_ID, SECRET_OBJECT_KEY, size, null, null);
            HashLoadOutcome outcome = loader.ensureQuickHash(target, context);

            assertThat(outcome.status()).isEqualTo(Status.LOADED);
            assertThat(outcome.fromCache()).isFalse();
            assertThat(outcome.quickHash()).isEqualTo(expected.quickHash());
            assertThat(outcome.sha256()).isEqualTo(expected.sha256());
            assertThat(stream.closed.get()).isTrue();
            verify(fileObjectMapper).updateDualHashIfAbsent(
                eq(FILE_OBJECT_ID + size), eq(expected.quickHash()), eq(expected.sha256()), any(Instant.class)
            );
        }
        verify(storageAdapter, never()).openRangeStream(any(), anyString(), anyLong(), anyLong());
    }

    /**
     * 验证大于 8 KB 文件（8193B 与 65536B）在 L2 阶段仅调用首尾 4 KB {@code openRangeStream} 并关闭两路流
     */
    @Test
    void shouldUseHeadAndTailRangeStreamsForLargeFileQuickHash() {
        stubOnlineSource();
        LoadContext context = LoadContext.withDefaultThreshold();

        for (int size : new int[]{8193, 65536}) {
            byte[] data = deterministicBytes(size, RANDOM_SEED + size);
            String expectedQuick = FileHashSupport.computeQuickHashFromBytes(data);
            TrackingInputStream headStream = new TrackingInputStream(Arrays.copyOfRange(data, 0, 4096));
            TrackingInputStream tailStream = new TrackingInputStream(Arrays.copyOfRange(data, size - 4096, size));

            when(storageAdapter.openRangeStream(storageConfig, SECRET_OBJECT_KEY, 0L, 4095L)).thenReturn(headStream);
            when(storageAdapter.openRangeStream(storageConfig, SECRET_OBJECT_KEY, size - 4096L, (long) size)).thenReturn(tailStream);

            TargetObject target = new TargetObject(FILE_OBJECT_ID + size, SOURCE_ID, SECRET_OBJECT_KEY, size, null, null);
            HashLoadOutcome outcome = loader.ensureQuickHash(target, context);

            assertThat(outcome.status()).isEqualTo(Status.LOADED);
            assertThat(outcome.quickHash()).isEqualTo(expectedQuick);
            assertThat(outcome.sha256()).isNull();
            assertThat(headStream.closed.get()).isTrue();
            assertThat(tailStream.closed.get()).isTrue();
            verify(fileObjectMapper).updateQuickHashIfAbsent(
                eq(FILE_OBJECT_ID + size), eq(expectedQuick), any(Instant.class)
            );
        }
        verify(storageAdapter, never()).openStream(any(), anyString());
    }

    /**
     * 验证 L3 全量 {@code ensureSha256} 在已有与缺失 {@code quick_hash} 场景下分别执行条件回写并关闭流
     *
     * @throws IOException 计算预期哈希异常
     */
    @Test
    void shouldComputeAndPersistFullSha256AfterValidatingLengthAndQuickHash() throws IOException {
        stubOnlineSource();
        LoadContext context = LoadContext.withDefaultThreshold();
        byte[] data = deterministicBytes(12000, RANDOM_SEED);
        FileHashResult expected = FileHashSupport.computeDualHash(new ByteArrayInputStream(data));

        TrackingInputStream streamWithQuick = new TrackingInputStream(data);
        when(storageAdapter.openStream(storageConfig, SECRET_OBJECT_KEY)).thenReturn(streamWithQuick);
        HashLoadOutcome withQuick = loader.ensureSha256(
            new TargetObject(1L, SOURCE_ID, SECRET_OBJECT_KEY, data.length, expected.quickHash(), null),
            context
        );
        assertThat(withQuick.status()).isEqualTo(Status.LOADED);
        assertThat(withQuick.sha256()).isEqualTo(expected.sha256());
        assertThat(withQuick.quickHash()).isEqualTo(expected.quickHash());
        assertThat(streamWithQuick.closed.get()).isTrue();
        verify(fileObjectMapper).updateSha256IfAbsent(eq(1L), eq(expected.sha256()), any(Instant.class));

        TrackingInputStream streamWithoutQuick = new TrackingInputStream(data);
        when(storageAdapter.openStream(storageConfig, SECRET_OBJECT_KEY)).thenReturn(streamWithoutQuick);
        HashLoadOutcome withoutQuick = loader.ensureSha256(
            new TargetObject(2L, SOURCE_ID, SECRET_OBJECT_KEY, data.length, null, null),
            context
        );
        assertThat(withoutQuick.status()).isEqualTo(Status.LOADED);
        assertThat(withoutQuick.sha256()).isEqualTo(expected.sha256());
        assertThat(withoutQuick.quickHash()).isEqualTo(expected.quickHash());
        assertThat(streamWithoutQuick.closed.get()).isTrue();
        verify(fileObjectMapper).updateDualHashIfAbsent(
            eq(2L), eq(expected.quickHash()), eq(expected.sha256()), any(Instant.class)
        );
    }

    /**
     * 验证 {@code OFFLINE}、{@code DISABLED} 与不存在的存储源直接跳过，零远端 I/O 与零写库
     */
    @Test
    void shouldSkipOfflineDisabledAndMissingSourcesWithoutRemoteIo() {
        StorageSource offline = buildSource(1L, HealthStatus.OFFLINE);
        StorageSource disabled = buildSource(2L, HealthStatus.DISABLED);
        when(storageSourceMapper.selectById(1L)).thenReturn(offline);
        when(storageSourceMapper.selectById(2L)).thenReturn(disabled);
        when(storageSourceMapper.selectById(3L)).thenReturn(null);

        LoadContext context = LoadContext.withDefaultThreshold();
        for (long sid : new long[]{1L, 2L, 3L}) {
            HashLoadOutcome outcome = loader.ensureQuickHash(
                new TargetObject(FILE_OBJECT_ID, sid, SECRET_OBJECT_KEY, 1024L, null, null),
                context
            );
            assertThat(outcome.status()).isEqualTo(Status.SKIPPED_SOURCE_UNAVAILABLE);
            assertThat(outcome.warningMessage()).doesNotContain(SECRET_OBJECT_KEY);
        }
        verifyNoInteractions(storageConfigCodec, storageAdapterFactory, storageAdapter, fileObjectMapper);
    }

    /**
     * 验证 {@code 404} 单文件缺失返回 {@code SKIPPED_NOT_FOUND}，绝不误降级或触发熔断且消息脱敏
     */
    @Test
    void shouldNotDegradeOrTripCircuitOn404NotFound() {
        stubOnlineSource();
        when(storageAdapter.openStream(storageConfig, SECRET_OBJECT_KEY))
            .thenThrow(StorageException.notFound("missing"));

        LoadContext context = LoadContext.withThreshold(2);
        for (int i = 0; i < 3; i++) {
            HashLoadOutcome outcome = loader.ensureQuickHash(
                new TargetObject(FILE_OBJECT_ID + i, SOURCE_ID, SECRET_OBJECT_KEY, 512L, null, null),
                context
            );
            assertThat(outcome.status()).isEqualTo(Status.SKIPPED_NOT_FOUND);
            assertThat(outcome.warningMessage()).doesNotContain(SECRET_OBJECT_KEY);
        }
        assertThat(context.isCircuitOpen(SOURCE_ID)).isFalse();
        assertThat(context.getConsecutiveFailureCount(SOURCE_ID)).isZero();
        verify(storageSourceMapper, never()).update(eq(null), any());
        verifyNoInteractions(fileObjectMapper);
    }

    /**
     * 验证 {@code 503} / I/O 异常触发静默降级与连续失败熔断，中间成功读取会重置连续计数
     */
    @Test
    void shouldDegradeOn503TripCircuitAfterConsecutiveFailuresAndResetOnSuccess() {
        stubOnlineSource();
        LoadContext context = LoadContext.withThreshold(2);

        when(storageAdapter.openStream(storageConfig, SECRET_OBJECT_KEY))
            .thenThrow(StorageException.unavailable("backend down"));
        HashLoadOutcome firstFail = loader.ensureQuickHash(
            new TargetObject(1L, SOURCE_ID, SECRET_OBJECT_KEY, 512L, null, null),
            context
        );
        assertThat(firstFail.status()).isEqualTo(Status.SKIPPED_REMOTE_ERROR);
        assertThat(firstFail.warningMessage()).doesNotContain(SECRET_OBJECT_KEY);
        assertThat(context.isCircuitOpen(SOURCE_ID)).isFalse();
        assertThat(context.getConsecutiveFailureCount(SOURCE_ID)).isEqualTo(1);
        verify(storageSourceMapper, times(1)).update(eq(null), any());

        // 中间成功读取清零连续失败计数
        byte[] okData = deterministicBytes(256, RANDOM_SEED);
        doReturn(new TrackingInputStream(okData)).when(storageAdapter).openStream(storageConfig, SECRET_OBJECT_KEY);
        HashLoadOutcome recovered = loader.ensureQuickHash(
            new TargetObject(2L, SOURCE_ID, SECRET_OBJECT_KEY, 256L, null, null),
            context
        );
        assertThat(recovered.status()).isEqualTo(Status.LOADED);
        assertThat(context.getConsecutiveFailureCount(SOURCE_ID)).isZero();

        // 再次连续 2 次 503/IOException 触发熔断，第 3 次零适配器调用直接短路
        doThrow(StorageException.unavailable("timeout"))
            .doReturn(new FailingInputStream(new IOException("broken pipe")))
            .when(storageAdapter).openStream(storageConfig, SECRET_OBJECT_KEY);
        assertThat(loader.ensureQuickHash(
            new TargetObject(3L, SOURCE_ID, SECRET_OBJECT_KEY, 256L, null, null), context
        ).status()).isEqualTo(Status.SKIPPED_REMOTE_ERROR);
        assertThat(loader.ensureQuickHash(
            new TargetObject(4L, SOURCE_ID, SECRET_OBJECT_KEY, 256L, null, null), context
        ).status()).isEqualTo(Status.SKIPPED_REMOTE_ERROR);
        assertThat(context.isCircuitOpen(SOURCE_ID)).isTrue();

        HashLoadOutcome shortCircuited = loader.ensureQuickHash(
            new TargetObject(5L, SOURCE_ID, SECRET_OBJECT_KEY, 256L, null, null), context
        );
        assertThat(shortCircuited.status()).isEqualTo(Status.SKIPPED_CIRCUIT_OPEN);
        verify(storageAdapter, times(4)).openStream(storageConfig, SECRET_OBJECT_KEY);
    }

    /**
     * 验证小文件与大文件遭遇截断、扩容或同长度篡改时返回 {@code SKIPPED_CONTENT_DRIFT}，零写库且不降级
     */
    @Test
    void shouldSkipDriftedTruncatedAndExpandedFilesWithoutWritingOrDegrading() {
        stubOnlineSource();
        LoadContext context = LoadContext.withDefaultThreshold();

        // 1. 小文件截断与扩容
        TrackingInputStream smallTruncated = new TrackingInputStream(deterministicBytes(100, 1L));
        when(storageAdapter.openStream(storageConfig, SECRET_OBJECT_KEY)).thenReturn(smallTruncated);
        assertThat(loader.ensureQuickHash(
            new TargetObject(1L, SOURCE_ID, SECRET_OBJECT_KEY, 200L, null, null), context
        ).status()).isEqualTo(Status.SKIPPED_CONTENT_DRIFT);
        assertThat(smallTruncated.closed.get()).isTrue();

        TrackingInputStream smallExpanded = new TrackingInputStream(deterministicBytes(201, 2L));
        when(storageAdapter.openStream(storageConfig, SECRET_OBJECT_KEY)).thenReturn(smallExpanded);
        assertThat(loader.ensureQuickHash(
            new TargetObject(2L, SOURCE_ID, SECRET_OBJECT_KEY, 200L, null, null), context
        ).status()).isEqualTo(Status.SKIPPED_CONTENT_DRIFT);
        assertThat(smallExpanded.closed.get()).isTrue();

        // 2. 大文件 L2 头部短读、尾部短读、尾部 Range 越界（BAD_REQUEST）
        TrackingInputStream shortHead = new TrackingInputStream(deterministicBytes(2048, 3L));
        when(storageAdapter.openRangeStream(storageConfig, SECRET_OBJECT_KEY, 0L, 4095L)).thenReturn(shortHead);
        assertThat(loader.ensureQuickHash(
            new TargetObject(3L, SOURCE_ID, SECRET_OBJECT_KEY, 9000L, null, null), context
        ).status()).isEqualTo(Status.SKIPPED_CONTENT_DRIFT);
        assertThat(shortHead.closed.get()).isTrue();

        TrackingInputStream fullHead = new TrackingInputStream(deterministicBytes(4096, 4L));
        TrackingInputStream shortTail = new TrackingInputStream(deterministicBytes(1024, 5L));
        when(storageAdapter.openRangeStream(storageConfig, SECRET_OBJECT_KEY, 0L, 4095L)).thenReturn(fullHead);
        when(storageAdapter.openRangeStream(storageConfig, SECRET_OBJECT_KEY, 9000L - 4096L, 9000L)).thenReturn(shortTail);
        assertThat(loader.ensureQuickHash(
            new TargetObject(4L, SOURCE_ID, SECRET_OBJECT_KEY, 9000L, null, null), context
        ).status()).isEqualTo(Status.SKIPPED_CONTENT_DRIFT);
        assertThat(fullHead.closed.get()).isTrue();
        assertThat(shortTail.closed.get()).isTrue();

        TrackingInputStream headOk = new TrackingInputStream(deterministicBytes(4096, 6L));
        when(storageAdapter.openRangeStream(storageConfig, SECRET_OBJECT_KEY, 0L, 4095L)).thenReturn(headOk);
        when(storageAdapter.openRangeStream(storageConfig, SECRET_OBJECT_KEY, 9000L - 4096L, 9000L))
            .thenThrow(StorageException.badRequest("out of range"));
        assertThat(loader.ensureQuickHash(
            new TargetObject(5L, SOURCE_ID, SECRET_OBJECT_KEY, 9000L, null, null), context
        ).status()).isEqualTo(Status.SKIPPED_CONTENT_DRIFT);

        // 大文件 L2 尾部多读出 1 字节（4097B）检出远端扩容，绝不写入脏 quick_hash
        TrackingInputStream headForExpand = new TrackingInputStream(deterministicBytes(4096, 9L));
        TrackingInputStream expandedTail = new TrackingInputStream(deterministicBytes(4097, 10L));
        doReturn(headForExpand).when(storageAdapter).openRangeStream(storageConfig, SECRET_OBJECT_KEY, 0L, 4095L);
        doReturn(expandedTail).when(storageAdapter)
            .openRangeStream(storageConfig, SECRET_OBJECT_KEY, 9000L - 4096L, 9000L);
        assertThat(loader.ensureQuickHash(
            new TargetObject(9L, SOURCE_ID, SECRET_OBJECT_KEY, 9000L, null, null), context
        ).status()).isEqualTo(Status.SKIPPED_CONTENT_DRIFT);
        assertThat(headForExpand.closed.get()).isTrue();
        assertThat(expandedTail.closed.get()).isTrue();
        assertThat(new TargetObject(9L, SOURCE_ID, SECRET_OBJECT_KEY, 9000L, null, null).toString())
            .doesNotContain(SECRET_OBJECT_KEY);

        // 3. 大文件 L3 截断、扩容与同长内容篡改
        byte[] original = deterministicBytes(10000, 7L);
        String originalQuick = FileHashSupport.computeQuickHashFromBytes(original);
        byte[] tampered = original.clone();
        tampered[0] ^= 0x01;

        TrackingInputStream l3Truncated = new TrackingInputStream(Arrays.copyOf(original, 9999));
        when(storageAdapter.openStream(storageConfig, SECRET_OBJECT_KEY)).thenReturn(l3Truncated);
        assertThat(loader.ensureSha256(
            new TargetObject(6L, SOURCE_ID, SECRET_OBJECT_KEY, original.length, originalQuick, null), context
        ).status()).isEqualTo(Status.SKIPPED_CONTENT_DRIFT);
        assertThat(l3Truncated.closed.get()).isTrue();

        TrackingInputStream l3Expanded = new TrackingInputStream(deterministicBytes(10001, 8L));
        when(storageAdapter.openStream(storageConfig, SECRET_OBJECT_KEY)).thenReturn(l3Expanded);
        assertThat(loader.ensureSha256(
            new TargetObject(7L, SOURCE_ID, SECRET_OBJECT_KEY, original.length, originalQuick, null), context
        ).status()).isEqualTo(Status.SKIPPED_CONTENT_DRIFT);
        assertThat(l3Expanded.closed.get()).isTrue();

        TrackingInputStream l3Tampered = new TrackingInputStream(tampered);
        when(storageAdapter.openStream(storageConfig, SECRET_OBJECT_KEY)).thenReturn(l3Tampered);
        assertThat(loader.ensureSha256(
            new TargetObject(8L, SOURCE_ID, SECRET_OBJECT_KEY, original.length, originalQuick, null), context
        ).status()).isEqualTo(Status.SKIPPED_CONTENT_DRIFT);
        assertThat(l3Tampered.closed.get()).isTrue();

        verify(storageSourceMapper, never()).update(eq(null), any());
        verifyNoInteractions(fileObjectMapper);
    }

    /**
     * 验证非法参数抛出 {@link IllegalArgumentException}
     */
    @Test
    void shouldRejectInvalidArguments() {
        LoadContext context = LoadContext.withDefaultThreshold();
        assertThatThrownBy(() -> loader.ensureQuickHash(null, context))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> loader.ensureSha256(
            new TargetObject(1L, SOURCE_ID, SECRET_OBJECT_KEY, 10L, null, null), null
        )).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> loader.ensureQuickHash(
            new TargetObject(1L, SOURCE_ID, SECRET_OBJECT_KEY, -1L, null, null), context
        )).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> LoadContext.withThreshold(0))
            .isInstanceOf(IllegalArgumentException.class);
    }

    /**
     * 验证远端读取 I/O 正常完成但触发内容漂移时仍会清零连续 {@code 503} 计数，避免误熔断
     */
    @Test
    void shouldResetFailureStreakWhenCompletedReadDetectsContentDrift() {
        stubOnlineSource();
        LoadContext context = LoadContext.withThreshold(2);

        // 场景 A：503 -> L2 大文件短读（完成传输但漂移）-> 503，不应误熔断
        doThrow(StorageException.unavailable("transient"))
            .when(storageAdapter).openStream(storageConfig, SECRET_OBJECT_KEY);
        assertThat(loader.ensureQuickHash(
            new TargetObject(1L, SOURCE_ID, SECRET_OBJECT_KEY, 512L, null, null), context
        ).status()).isEqualTo(Status.SKIPPED_REMOTE_ERROR);
        assertThat(context.getConsecutiveFailureCount(SOURCE_ID)).isEqualTo(1);

        doReturn(new TrackingInputStream(deterministicBytes(2048, 11L)))
            .when(storageAdapter).openRangeStream(storageConfig, SECRET_OBJECT_KEY, 0L, 4095L);
        assertThat(loader.ensureQuickHash(
            new TargetObject(2L, SOURCE_ID, SECRET_OBJECT_KEY, 9000L, null, null), context
        ).status()).isEqualTo(Status.SKIPPED_CONTENT_DRIFT);
        assertThat(context.getConsecutiveFailureCount(SOURCE_ID)).isZero();

        assertThat(loader.ensureQuickHash(
            new TargetObject(3L, SOURCE_ID, SECRET_OBJECT_KEY, 512L, null, null), context
        ).status()).isEqualTo(Status.SKIPPED_REMOTE_ERROR);
        assertThat(context.getConsecutiveFailureCount(SOURCE_ID)).isEqualTo(1);
        assertThat(context.isCircuitOpen(SOURCE_ID)).isFalse();

        // 场景 B：当前连续计数为 1，L3 正常读完但发生长度漂移，同样应清零连续计数
        doReturn(new TrackingInputStream(deterministicBytes(1000, 12L)))
            .when(storageAdapter).openStream(storageConfig, SECRET_OBJECT_KEY);
        assertThat(loader.ensureSha256(
            new TargetObject(4L, SOURCE_ID, SECRET_OBJECT_KEY, 2000L, null, null), context
        ).status()).isEqualTo(Status.SKIPPED_CONTENT_DRIFT);
        assertThat(context.getConsecutiveFailureCount(SOURCE_ID)).isZero();
        assertThat(context.isCircuitOpen(SOURCE_ID)).isFalse();
    }

    /**
     * 验证小文件缺失 {@code quick_hash} 但已有 {@code sha256} 时，同长篡改会判定为漂移且零写库
     *
     * @throws IOException 计算预期哈希异常
     */
    @Test
    void shouldDetectDriftWhenSmallFileComputedShaDiffersFromStoredSha256() throws IOException {
        stubOnlineSource();
        LoadContext context = LoadContext.withDefaultThreshold();
        byte[] original = deterministicBytes(512, 21L);
        FileHashResult expectedOriginal = FileHashSupport.computeDualHash(new ByteArrayInputStream(original));
        byte[] tampered = original.clone();
        tampered[0] ^= 0x01;

        TrackingInputStream tamperedStream = new TrackingInputStream(tampered);
        doReturn(tamperedStream).when(storageAdapter).openStream(storageConfig, SECRET_OBJECT_KEY);

        HashLoadOutcome outcome = loader.ensureQuickHash(
            new TargetObject(FILE_OBJECT_ID, SOURCE_ID, SECRET_OBJECT_KEY, original.length, null, expectedOriginal.sha256()),
            context
        );

        assertThat(outcome.status()).isEqualTo(Status.SKIPPED_CONTENT_DRIFT);
        assertThat(outcome.isSuccess()).isFalse();
        assertThat(tamperedStream.closed.get()).isTrue();
        verify(storageSourceMapper, never()).update(eq(null), any());
        verifyNoInteractions(fileObjectMapper);
    }

    /**
     * 验证非 Range 的 {@code openStream} 抛出 {@code BAD_REQUEST} 时归类为远端/配置错误而非内容漂移
     */
    @Test
    void shouldClassifyOpenStreamBadRequestAsRemoteErrorInsteadOfContentDrift() {
        stubOnlineSource();
        LoadContext context = LoadContext.withDefaultThreshold();
        doThrow(StorageException.badRequest("invalid bucket config"))
            .when(storageAdapter).openStream(storageConfig, SECRET_OBJECT_KEY);

        HashLoadOutcome smallL2 = loader.ensureQuickHash(
            new TargetObject(1L, SOURCE_ID, SECRET_OBJECT_KEY, 512L, null, null), context
        );
        HashLoadOutcome largeL3 = loader.ensureSha256(
            new TargetObject(2L, SOURCE_ID, SECRET_OBJECT_KEY, 12000L, null, null), context
        );

        assertThat(smallL2.status()).isEqualTo(Status.SKIPPED_REMOTE_ERROR);
        assertThat(largeL3.status()).isEqualTo(Status.SKIPPED_REMOTE_ERROR);
        assertThat(context.getConsecutiveFailureCount(SOURCE_ID)).isZero();
        assertThat(context.isCircuitOpen(SOURCE_ID)).isFalse();
        verify(storageSourceMapper, never()).update(eq(null), any());
        verifyNoInteractions(fileObjectMapper);
    }

    private void stubOnlineSource() {
        StorageSource online = buildSource(SOURCE_ID, HealthStatus.ONLINE);
        when(storageSourceMapper.selectById(SOURCE_ID)).thenReturn(online);
        when(storageConfigCodec.decryptConfig(SOURCE_ID, StorageType.LOCAL, "/mock-root", "cipher"))
            .thenReturn(storageConfig);
        when(storageAdapterFactory.getAdapter(StorageType.LOCAL)).thenReturn(storageAdapter);
    }

    private StorageSource buildSource(Long id, HealthStatus healthStatus) {
        StorageSource source = new StorageSource();
        source.setId(id);
        source.setSourceType(StorageType.LOCAL);
        source.setBasePath("/mock-root");
        source.setEncryptedConfig("cipher");
        source.setHealthStatus(healthStatus);
        return source;
    }

    private byte[] deterministicBytes(int size, long seed) {
        byte[] data = new byte[size];
        new Random(seed).nextBytes(data);
        return data;
    }

    private static final class TrackingInputStream extends ByteArrayInputStream {

        private final AtomicBoolean closed = new AtomicBoolean(false);

        private TrackingInputStream(byte[] buf) {
            super(buf);
        }

        @Override
        public void close() throws IOException {
            closed.set(true);
            super.close();
        }
    }

    private static final class FailingInputStream extends InputStream {

        private final IOException failure;

        private FailingInputStream(IOException failure) {
            this.failure = failure;
        }

        @Override
        public int read() throws IOException {
            throw failure;
        }
    }
}
