package com.multiclouddrive.dedup;

import com.multiclouddrive.dedup.model.HashLoadOutcome;
import com.multiclouddrive.dedup.model.HashLoadOutcome.Status;
import com.multiclouddrive.dedup.support.DedupHashLoader;
import com.multiclouddrive.dedup.support.DedupHashLoader.LoadContext;
import com.multiclouddrive.dedup.support.DedupHashLoader.TargetObject;
import com.multiclouddrive.source.entity.StorageSource;
import com.multiclouddrive.source.mapper.StorageSourceMapper;
import com.multiclouddrive.storage.StorageConfigCodec;
import com.multiclouddrive.storage.model.HealthStatus;
import com.multiclouddrive.storage.model.StorageConfig;
import com.multiclouddrive.storage.model.StorageType;
import com.multiclouddrive.vfs.entity.FileObject;
import com.multiclouddrive.vfs.mapper.FileObjectMapper;
import com.multiclouddrive.vfs.support.FileHashSupport;
import com.multiclouddrive.vfs.support.FileHashSupport.FileHashResult;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Random;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link DedupHashLoader} 与真实 PostgreSQL 及 {@code LocalStorageAdapter} 端到端集成测试
 */
@SpringBootTest
@ActiveProfiles("test")
class DedupHashLoaderIntegrationTest {

    /**
     * 集成测试专用命名前缀（不含 SQL 通配符）
     */
    private static final String TEST_PREFIX = "dedup-hash-it-";

    /**
     * 固定随机种子，确保测试可重复
     */
    private static final long RANDOM_SEED = 20261230L;

    /**
     * 待测双哈希懒加载器
     */
    @Autowired
    private DedupHashLoader dedupHashLoader;

    /**
     * 物理文件对象表 Mapper
     */
    @Autowired
    private FileObjectMapper fileObjectMapper;

    /**
     * 存储源表 Mapper
     */
    @Autowired
    private StorageSourceMapper storageSourceMapper;

    /**
     * 存储配置加解密编解码器
     */
    @Autowired
    private StorageConfigCodec storageConfigCodec;

    /**
     * PostgreSQL 清理工具
     */
    @Autowired
    private JdbcTemplate jdbcTemplate;

    /**
     * 用例执行前清理残留测试数据
     */
    @BeforeEach
    void setUp() {
        cleanUpTestData();
    }

    /**
     * 用例执行后清理测试数据
     */
    @AfterEach
    void tearDown() {
        cleanUpTestData();
    }

    /**
     * 验证 1B/8192B 单流双算回写缓存复用，以及 8193B/65536B 分层回写且条件更新不覆盖已有非空哈希
     *
     * @param tempDir JUnit 临时本地目录
     * @throws IOException 写入测试文件异常
     */
    @Test
    void shouldComputeAndPersistDualHashesMatchingFileHashSupportAcrossBoundarySizes(@TempDir Path tempDir)
        throws IOException {
        StorageSource source = insertLocalSource(TEST_PREFIX + "online", tempDir, HealthStatus.ONLINE);
        LoadContext context = LoadContext.withDefaultThreshold();

        for (int size : new int[]{1, 8192}) {
            String key = "small-" + size + ".bin";
            byte[] data = deterministicBytes(size, RANDOM_SEED + size);
            Path filePath = tempDir.resolve(key);
            Files.write(filePath, data);
            FileHashResult expected = FileHashSupport.computeDualHash(new ByteArrayInputStream(data));
            FileObject fo = insertFileObject(source.getId(), key, size);

            HashLoadOutcome quickOutcome = dedupHashLoader.ensureQuickHash(toTarget(fo), context);
            assertThat(quickOutcome.status()).isEqualTo(Status.LOADED);
            assertThat(quickOutcome.quickHash()).isEqualTo(expected.quickHash());
            assertThat(quickOutcome.sha256()).isEqualTo(expected.sha256());

            FileObject reloaded = fileObjectMapper.selectById(fo.getId());
            assertThat(reloaded.getQuickHash()).isEqualTo(expected.quickHash());
            assertThat(reloaded.getSha256()).isEqualTo(expected.sha256());

            // 删除磁盘文件后再调 L3，证明已命中 DB 缓存、零额外 I/O
            Files.delete(filePath);
            HashLoadOutcome shaCached = dedupHashLoader.ensureSha256(toTarget(reloaded), context);
            assertThat(shaCached.status()).isEqualTo(Status.CACHED);
            assertThat(shaCached.fromCache()).isTrue();
            assertThat(shaCached.sha256()).isEqualTo(expected.sha256());
        }

        for (int size : new int[]{8193, 65536}) {
            String key = "large-" + size + ".bin";
            byte[] data = deterministicBytes(size, RANDOM_SEED + size);
            Files.write(tempDir.resolve(key), data);
            FileHashResult expected = FileHashSupport.computeDualHash(new ByteArrayInputStream(data));
            FileObject fo = insertFileObject(source.getId(), key, size);

            HashLoadOutcome quickOutcome = dedupHashLoader.ensureQuickHash(toTarget(fo), context);
            assertThat(quickOutcome.status()).isEqualTo(Status.LOADED);
            assertThat(quickOutcome.quickHash()).isEqualTo(expected.quickHash());
            assertThat(quickOutcome.sha256()).isNull();

            FileObject afterL2 = fileObjectMapper.selectById(fo.getId());
            assertThat(afterL2.getQuickHash()).isEqualTo(expected.quickHash());
            assertThat(afterL2.getSha256()).isNull();

            // 验证条件回写不覆盖已有 quick_hash
            Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
            assertThat(fileObjectMapper.updateQuickHashIfAbsent(fo.getId(), "overwrite-attempt", now)).isZero();
            assertThat(fileObjectMapper.selectById(fo.getId()).getQuickHash()).isEqualTo(expected.quickHash());

            HashLoadOutcome shaOutcome = dedupHashLoader.ensureSha256(toTarget(afterL2), context);
            assertThat(shaOutcome.status()).isEqualTo(Status.LOADED);
            assertThat(shaOutcome.sha256()).isEqualTo(expected.sha256());

            FileObject afterL3 = fileObjectMapper.selectById(fo.getId());
            assertThat(afterL3.getSha256()).isEqualTo(expected.sha256());
            assertThat(fileObjectMapper.updateSha256IfAbsent(fo.getId(), "overwrite-attempt", now)).isZero();
            assertThat(fileObjectMapper.updateDualHashIfAbsent(fo.getId(), "ow-q", "ow-s", now)).isZero();
            assertThat(fileObjectMapper.selectById(fo.getId()).getSha256()).isEqualTo(expected.sha256());
        }
    }

    /**
     * 验证离线/停用源跳过、{@code 404} 缺失文件不误降级以及截断/同长篡改不写脏哈希
     *
     * @param tempDir JUnit 临时本地目录
     * @throws IOException 写入测试文件异常
     */
    @Test
    void shouldSkipOfflineDisabledSourcesNotFoundAndDriftedFilesWithoutDegrading(@TempDir Path tempDir)
        throws IOException {
        StorageSource offline = insertLocalSource(TEST_PREFIX + "offline", tempDir, HealthStatus.OFFLINE);
        StorageSource disabled = insertLocalSource(TEST_PREFIX + "disabled", tempDir, HealthStatus.DISABLED);
        StorageSource online = insertLocalSource(TEST_PREFIX + "drift", tempDir, HealthStatus.ONLINE);
        LoadContext context = LoadContext.withDefaultThreshold();

        FileObject offlineFo = insertFileObject(offline.getId(), "off.bin", 1024L);
        FileObject disabledFo = insertFileObject(disabled.getId(), "dis.bin", 1024L);
        assertThat(dedupHashLoader.ensureQuickHash(toTarget(offlineFo), context).status())
            .isEqualTo(Status.SKIPPED_SOURCE_UNAVAILABLE);
        assertThat(dedupHashLoader.ensureQuickHash(toTarget(disabledFo), context).status())
            .isEqualTo(Status.SKIPPED_SOURCE_UNAVAILABLE);

        String missingKey = "private/missing-secret.bin";
        FileObject missingFo = insertFileObject(online.getId(), missingKey, 512L);
        HashLoadOutcome missingOutcome = dedupHashLoader.ensureQuickHash(toTarget(missingFo), context);
        assertThat(missingOutcome.status()).isEqualTo(Status.SKIPPED_NOT_FOUND);
        assertThat(missingOutcome.warningMessage()).doesNotContain(missingKey);

        // 小文件截断
        Files.write(tempDir.resolve("small-trunc.bin"), deterministicBytes(100, 1L));
        FileObject smallTruncFo = insertFileObject(online.getId(), "small-trunc.bin", 256L);
        assertThat(dedupHashLoader.ensureQuickHash(toTarget(smallTruncFo), context).status())
            .isEqualTo(Status.SKIPPED_CONTENT_DRIFT);

        // 大文件外部截断至 5000B 导致尾部 Range 越界
        Files.write(tempDir.resolve("large-trunc.bin"), deterministicBytes(5000, 2L));
        FileObject largeTruncFo = insertFileObject(online.getId(), "large-trunc.bin", 10000L);
        assertThat(dedupHashLoader.ensureQuickHash(toTarget(largeTruncFo), context).status())
            .isEqualTo(Status.SKIPPED_CONTENT_DRIFT);

        // L3 同长内容篡改
        byte[] original = deterministicBytes(12000, 3L);
        String originalQuick = FileHashSupport.computeQuickHashFromBytes(original);
        byte[] tampered = original.clone();
        tampered[10] ^= 0x7F;
        Files.write(tempDir.resolve("tampered.bin"), tampered);
        FileObject tamperedFo = insertFileObject(online.getId(), "tampered.bin", original.length);
        tamperedFo.setQuickHash(originalQuick);
        fileObjectMapper.updateById(tamperedFo);
        assertThat(dedupHashLoader.ensureSha256(toTarget(tamperedFo), context).status())
            .isEqualTo(Status.SKIPPED_CONTENT_DRIFT);

        assertThat(fileObjectMapper.selectById(smallTruncFo.getId()).getQuickHash()).isNull();
        assertThat(fileObjectMapper.selectById(largeTruncFo.getId()).getQuickHash()).isNull();
        assertThat(fileObjectMapper.selectById(tamperedFo.getId()).getSha256()).isNull();
        assertThat(storageSourceMapper.selectById(online.getId()).getHealthStatus()).isEqualTo(HealthStatus.ONLINE);
    }

    /**
     * 验证 {@code ONLINE} 本地存储源根目录不可达（503）时静默降级为 {@code DEGRADED} 并触发单任务熔断
     *
     * @param tempDir JUnit 临时本地目录
     */
    @Test
    void shouldDegradeOnlineSourceOn503AndTripPerTaskCircuitBreaker(@TempDir Path tempDir) {
        Path nonexistentRoot = tempDir.resolve("removed-mount");
        StorageSource source = insertLocalSource(TEST_PREFIX + "unavailable", nonexistentRoot, HealthStatus.ONLINE);
        FileObject fo1 = insertFileObject(source.getId(), "a.bin", 512L);
        FileObject fo2 = insertFileObject(source.getId(), "b.bin", 512L);
        FileObject fo3 = insertFileObject(source.getId(), "c.bin", 512L);
        LoadContext context = LoadContext.withThreshold(2);

        HashLoadOutcome first = dedupHashLoader.ensureQuickHash(toTarget(fo1), context);
        assertThat(first.status()).isEqualTo(Status.SKIPPED_REMOTE_ERROR);
        assertThat(storageSourceMapper.selectById(source.getId()).getHealthStatus())
            .isEqualTo(HealthStatus.DEGRADED);
        assertThat(context.isCircuitOpen(source.getId())).isFalse();

        HashLoadOutcome second = dedupHashLoader.ensureQuickHash(toTarget(fo2), context);
        assertThat(second.status()).isEqualTo(Status.SKIPPED_REMOTE_ERROR);
        assertThat(context.isCircuitOpen(source.getId())).isTrue();

        HashLoadOutcome third = dedupHashLoader.ensureQuickHash(toTarget(fo3), context);
        assertThat(third.status()).isEqualTo(Status.SKIPPED_CIRCUIT_OPEN);
    }

    private StorageSource insertLocalSource(String name, Path baseDir, HealthStatus status) {
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        StorageConfig config = StorageConfig.builder()
            .sourceType(StorageType.LOCAL)
            .basePath(baseDir.toString())
            .build();
        StorageSource source = new StorageSource();
        source.setName(name);
        source.setSourceType(StorageType.LOCAL);
        source.setBasePath(baseDir.toString());
        source.setEncryptedConfig(storageConfigCodec.encryptConfig(config));
        source.setTotalBytes(1024L * 1024L);
        source.setUsedBytes(0L);
        source.setPriorityWeight(50);
        source.setHealthStatus(status);
        source.setCreatedAt(now);
        source.setUpdatedAt(now);
        storageSourceMapper.insert(source);
        return source;
    }

    private FileObject insertFileObject(Long sourceId, String objectKey, long fileSize) {
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        FileObject fo = new FileObject();
        fo.setStorageSourceId(sourceId);
        fo.setObjectKey(objectKey);
        fo.setFileSize(fileSize);
        fo.setMimeType("application/octet-stream");
        fo.setRefCount(1);
        fo.setCreatedAt(now);
        fo.setUpdatedAt(now);
        fileObjectMapper.insert(fo);
        return fo;
    }

    private TargetObject toTarget(FileObject fo) {
        return new TargetObject(
            fo.getId(), fo.getStorageSourceId(), fo.getObjectKey(),
            fo.getFileSize(), fo.getQuickHash(), fo.getSha256()
        );
    }

    private byte[] deterministicBytes(int size, long seed) {
        byte[] data = new byte[size];
        new Random(seed).nextBytes(data);
        return data;
    }

    private void cleanUpTestData() {
        jdbcTemplate.update(
            "DELETE FROM file_object WHERE storage_source_id IN (SELECT id FROM storage_source WHERE name LIKE ?)",
            TEST_PREFIX + "%"
        );
        jdbcTemplate.update("DELETE FROM storage_source WHERE name LIKE ?", TEST_PREFIX + "%");
    }
}
