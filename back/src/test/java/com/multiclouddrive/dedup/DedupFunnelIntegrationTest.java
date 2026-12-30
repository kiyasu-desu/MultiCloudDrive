package com.multiclouddrive.dedup;

import com.multiclouddrive.dedup.entity.DedupGroup;
import com.multiclouddrive.dedup.entity.DedupGroupItem;
import com.multiclouddrive.dedup.entity.DedupTask;
import com.multiclouddrive.dedup.mapper.DedupGroupItemMapper;
import com.multiclouddrive.dedup.mapper.DedupGroupMapper;
import com.multiclouddrive.dedup.mapper.DedupTaskMapper;
import com.multiclouddrive.dedup.model.DedupTaskStatus;
import com.multiclouddrive.dedup.service.DedupFunnelExecutor;
import com.multiclouddrive.source.entity.StorageSource;
import com.multiclouddrive.source.mapper.StorageSourceMapper;
import com.multiclouddrive.storage.StorageConfigCodec;
import com.multiclouddrive.storage.model.HealthStatus;
import com.multiclouddrive.storage.model.StorageConfig;
import com.multiclouddrive.storage.model.StorageType;
import com.multiclouddrive.vfs.entity.FileObject;
import com.multiclouddrive.vfs.entity.VirtualNode;
import com.multiclouddrive.vfs.mapper.FileObjectMapper;
import com.multiclouddrive.vfs.mapper.VirtualNodeMapper;
import com.multiclouddrive.vfs.model.VirtualNodeStatus;
import com.multiclouddrive.vfs.model.VirtualNodeType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link DedupFunnelExecutor} 与真实 PostgreSQL 及双 {@code LocalStorageAdapter} 端到端集成测试
 */
@SpringBootTest
@ActiveProfiles("test")
class DedupFunnelIntegrationTest {

    /**
     * 集成测试专用命名前缀（不含 SQL 通配符）
     */
    private static final String TEST_PREFIX = "dedup-funnel-it-";

    /**
     * 固定随机种子，确保测试样本可重复
     */
    private static final long RANDOM_SEED = 20261230L;

    /**
     * 三级漏斗查重核心引擎
     */
    @Autowired
    private DedupFunnelExecutor funnelExecutor;

    /**
     * 查重任务表 Mapper
     */
    @Autowired
    private DedupTaskMapper dedupTaskMapper;

    /**
     * 冗余簇表 Mapper
     */
    @Autowired
    private DedupGroupMapper dedupGroupMapper;

    /**
     * 冗余簇成员表 Mapper
     */
    @Autowired
    private DedupGroupItemMapper dedupGroupItemMapper;

    /**
     * 存储源表 Mapper
     */
    @Autowired
    private StorageSourceMapper storageSourceMapper;

    /**
     * 物理文件对象表 Mapper
     */
    @Autowired
    private FileObjectMapper fileObjectMapper;

    /**
     * 虚拟节点表 Mapper
     */
    @Autowired
    private VirtualNodeMapper virtualNodeMapper;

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
     * 当前用例创建的查重任务主键列表，供结束时精确清理
     */
    private final List<Long> createdTaskIds = new ArrayList<>();

    /**
     * 用例执行前清理残留测试数据
     */
    @BeforeEach
    void setUp() {
        cleanUpTestData();
    }

    /**
     * 用例执行后按外键顺序清理测试数据
     */
    @AfterEach
    void tearDown() {
        cleanUpTestData();
    }

    /**
     * 验证全库跨源扫描、单源范围扫描、分层哈希落库与删盘二次扫描 100% 复用缓存零额外 I/O
     *
     * @param dirA 高权重存储源临时根目录
     * @param dirB 低权重存储源临时根目录
     * @throws IOException 写入测试样本异常
     */
    @Test
    void shouldExecuteCrossSourceAndSingleSourceFunnelAndReuseCachedHashesOnRescan(
        @TempDir Path dirA,
        @TempDir Path dirB
    ) throws IOException {
        StorageSource srcHigh = insertLocalSource(TEST_PREFIX + "src-high", dirA, HealthStatus.ONLINE, 80);
        StorageSource srcLow = insertLocalSource(TEST_PREFIX + "src-low", dirB, HealthStatus.ONLINE, 30);

        // 0 字节文件（排除）
        FileObject emptyFoA = writeAndInsert(dirA, srcHigh.getId(), "empty-a.bin", new byte[0]);
        FileObject emptyFoB = writeAndInsert(dirB, srcLow.getId(), "empty-b.bin", new byte[0]);
        insertFileNode(0L, TEST_PREFIX + "empty-a.bin", emptyFoA.getId(), VirtualNodeStatus.ACTIVE);
        insertFileNode(0L, TEST_PREFIX + "empty-b.bin", emptyFoB.getId(), VirtualNodeStatus.ACTIVE);

        // 唯一大小（L1 淘汰，双哈希保持 null）
        FileObject uniqueFo = writeAndInsert(dirA, srcHigh.getId(), "unique.bin", deterministicBytes(1234, 1L));
        insertFileNode(0L, TEST_PREFIX + "unique.bin", uniqueFo.getId(), VirtualNodeStatus.ACTIVE);

        // 同大小异首尾（L2 淘汰，仅 quick_hash 落库）
        byte[] l2a = deterministicBytes(10000, 2L);
        byte[] l2b = l2a.clone();
        l2b[0] ^= 0x11;
        FileObject l2FoA = writeAndInsert(dirA, srcHigh.getId(), "l2-a.bin", l2a);
        FileObject l2FoB = writeAndInsert(dirB, srcLow.getId(), "l2-b.bin", l2b);
        insertFileNode(0L, TEST_PREFIX + "l2-a.bin", l2FoA.getId(), VirtualNodeStatus.ACTIVE);
        insertFileNode(0L, TEST_PREFIX + "l2-b.bin", l2FoB.getId(), VirtualNodeStatus.ACTIVE);

        // 同首尾异中间（L3 淘汰，双哈希落库但不成簇）
        byte[] l3a = deterministicBytes(12000, 3L);
        byte[] l3b = l3a.clone();
        l3b[6000] ^= 0x22;
        FileObject l3FoA = writeAndInsert(dirA, srcHigh.getId(), "l3-a.bin", l3a);
        FileObject l3FoB = writeAndInsert(dirB, srcLow.getId(), "l3-b.bin", l3b);
        insertFileNode(0L, TEST_PREFIX + "l3-a.bin", l3FoA.getId(), VirtualNodeStatus.ACTIVE);
        insertFileNode(0L, TEST_PREFIX + "l3-b.bin", l3FoB.getId(), VirtualNodeStatus.ACTIVE);

        // 跨源精确重复（10240B x 3）
        byte[] exactLarge = deterministicBytes(10240, 4L);
        VirtualNode docsDir = insertDirNode(0L, TEST_PREFIX + "docs", VirtualNodeStatus.ACTIVE);
        VirtualNode bakDir = insertDirNode(0L, TEST_PREFIX + "bak", VirtualNodeStatus.ACTIVE);
        VirtualNode bak2025Dir = insertDirNode(bakDir.getId(), "2025", VirtualNodeStatus.ACTIVE);
        FileObject dupFo1 = writeAndInsert(dirA, srcHigh.getId(), "report-1.pdf", exactLarge);
        FileObject dupFo2 = writeAndInsert(dirB, srcLow.getId(), "report-2.pdf", exactLarge);
        FileObject dupFo3 = writeAndInsert(dirA, srcHigh.getId(), "report-3.pdf", exactLarge);
        VirtualNode bestNode = insertFileNode(docsDir.getId(), "report.pdf", dupFo1.getId(), VirtualNodeStatus.ACTIVE);
        insertFileNode(0L, TEST_PREFIX + "report.pdf", dupFo2.getId(), VirtualNodeStatus.ACTIVE);
        insertFileNode(bak2025Dir.getId(), "report.pdf", dupFo3.getId(), VirtualNodeStatus.ACTIVE);

        // 共享 file_object 多引用（500B 小文件：srcHigh 同一 fo 挂 2 个节点 + srcLow 挂 1 个节点）
        byte[] exactSmall = deterministicBytes(500, 5L);
        FileObject sharedFo = writeAndInsert(dirA, srcHigh.getId(), "shared.txt", exactSmall);
        sharedFo.setRefCount(2);
        fileObjectMapper.updateById(sharedFo);
        FileObject otherSmallFo = writeAndInsert(dirB, srcLow.getId(), "small-copy.txt", exactSmall);
        insertFileNode(0L, TEST_PREFIX + "shared-1.txt", sharedFo.getId(), VirtualNodeStatus.ACTIVE);
        insertFileNode(0L, TEST_PREFIX + "shared-2.txt", sharedFo.getId(), VirtualNodeStatus.ACTIVE);
        insertFileNode(0L, TEST_PREFIX + "shared-low.txt", otherSmallFo.getId(), VirtualNodeStatus.ACTIVE);

        // 回收站文件与断裂祖先链文件（均应排除）
        FileObject recycledFo = writeAndInsert(dirA, srcHigh.getId(), "recycled.bin", exactLarge);
        insertFileNode(0L, TEST_PREFIX + "recycled.bin", recycledFo.getId(), VirtualNodeStatus.RECYCLED);
        VirtualNode recycledParent = insertDirNode(0L, TEST_PREFIX + "gone-parent", VirtualNodeStatus.RECYCLED);
        FileObject orphanFo = writeAndInsert(dirA, srcHigh.getId(), "orphan.bin", exactLarge);
        insertFileNode(recycledParent.getId(), "orphan.bin", orphanFo.getId(), VirtualNodeStatus.ACTIVE);

        // 1. 全库扫描
        DedupTask fullTask = funnelExecutor.executeTask(insertRunningTask(null).getId());
        assertThat(fullTask.getStatus()).isEqualTo(DedupTaskStatus.COMPLETED);
        assertThat(fullTask.getScannedFiles()).isEqualTo(11);
        assertThat(fullTask.getL1Candidates()).isEqualTo(10);
        assertThat(fullTask.getL2Candidates()).isEqualTo(8);
        assertThat(fullTask.getDuplicateGroups()).isEqualTo(2);
        assertThat(fullTask.getReclaimableBytes()).isEqualTo(2L * 10240L + 500L);
        assertThat(fullTask.getErrorMessage()).isNull();

        List<DedupGroup> fullGroups = dedupGroupMapper.selectByTaskId(fullTask.getId());
        assertThat(fullGroups).hasSize(2);
        assertThat(fullGroups.getFirst().getFileSize()).isEqualTo(10240L);
        assertThat(fullGroups.getFirst().getReclaimableBytes()).isEqualTo(20480L);
        List<DedupGroupItem> largeItems = dedupGroupItemMapper.selectByGroupId(fullGroups.getFirst().getId());
        assertThat(largeItems.getFirst().getVirtualNodeId()).isEqualTo(bestNode.getId());
        assertThat(largeItems.getFirst().getRecommended()).isTrue();
        assertThat(fullGroups.get(1).getFileSize()).isEqualTo(500L);
        assertThat(fullGroups.get(1).getFileCount()).isEqualTo(3);
        assertThat(fullGroups.get(1).getReclaimableBytes()).isEqualTo(500L);

        // 验证各层哈希缓存落库策略
        FileObject reloadedUnique = fileObjectMapper.selectById(uniqueFo.getId());
        assertThat(reloadedUnique.getQuickHash()).isNull();
        assertThat(reloadedUnique.getSha256()).isNull();
        FileObject reloadedL2 = fileObjectMapper.selectById(l2FoA.getId());
        assertThat(reloadedL2.getQuickHash()).isNotBlank();
        assertThat(reloadedL2.getSha256()).isNull();
        FileObject reloadedL3 = fileObjectMapper.selectById(l3FoA.getId());
        assertThat(reloadedL3.getQuickHash()).isNotBlank();
        assertThat(reloadedL3.getSha256()).isNotBlank();

        // 2. 单源范围扫描（srcHigh）
        DedupTask scopedTask = funnelExecutor.executeTask(insertRunningTask(srcHigh.getId()).getId());
        assertThat(scopedTask.getStatus()).isEqualTo(DedupTaskStatus.COMPLETED);
        assertThat(scopedTask.getDuplicateGroups()).isEqualTo(2);
        assertThat(scopedTask.getReclaimableBytes()).isEqualTo(10240L);

        // 3. 删除全部物理文件后二次全库扫描，验证 100% 复用 DB 缓存零远端 I/O
        deleteFilesInDir(dirA);
        deleteFilesInDir(dirB);
        DedupTask rescanTask = funnelExecutor.executeTask(insertRunningTask(null).getId());
        assertThat(rescanTask.getStatus()).isEqualTo(DedupTaskStatus.COMPLETED);
        assertThat(rescanTask.getDuplicateGroups()).isEqualTo(2);
        assertThat(rescanTask.getReclaimableBytes()).isEqualTo(2L * 10240L + 500L);
        assertThat(rescanTask.getErrorMessage()).isNull();
    }

    /**
     * 验证混合 {@code 404} 缺失文件与 {@code OFFLINE} 源时任务仍 {@code COMPLETED} 且告警脱敏不含 {@code objectKey}
     *
     * @param dirOnline  在线存储源临时根目录
     * @param dirOffline 离线存储源临时根目录
     * @throws IOException 写入测试样本异常
     */
    @Test
    void shouldHandlePartialSkippedFilesWithSanitizedWarningSummary(
        @TempDir Path dirOnline,
        @TempDir Path dirOffline
    ) throws IOException {
        StorageSource online = insertLocalSource(TEST_PREFIX + "part-online", dirOnline, HealthStatus.ONLINE, 50);
        StorageSource offline = insertLocalSource(TEST_PREFIX + "part-offline", dirOffline, HealthStatus.OFFLINE, 50);

        byte[] payload = deterministicBytes(9000, 9L);
        FileObject ok1 = writeAndInsert(dirOnline, online.getId(), "ok-1.bin", payload);
        FileObject ok2 = writeAndInsert(dirOnline, online.getId(), "ok-2.bin", payload);
        String missingKey = "private/missing-secret-key.bin";
        FileObject missingFo = insertFileObject(online.getId(), missingKey, payload.length);
        String offlineKey = "private/offline-secret-key.bin";
        FileObject offlineFo = insertFileObject(offline.getId(), offlineKey, payload.length);

        insertFileNode(0L, TEST_PREFIX + "ok-1.bin", ok1.getId(), VirtualNodeStatus.ACTIVE);
        insertFileNode(0L, TEST_PREFIX + "ok-2.bin", ok2.getId(), VirtualNodeStatus.ACTIVE);
        insertFileNode(0L, TEST_PREFIX + "missing.bin", missingFo.getId(), VirtualNodeStatus.ACTIVE);
        insertFileNode(0L, TEST_PREFIX + "offline.bin", offlineFo.getId(), VirtualNodeStatus.ACTIVE);

        DedupTask task = funnelExecutor.executeTask(insertRunningTask(null).getId());
        assertThat(task.getStatus()).isEqualTo(DedupTaskStatus.COMPLETED);
        assertThat(task.getDuplicateGroups()).isEqualTo(1);
        assertThat(task.getReclaimableBytes()).isEqualTo(9000L);
        assertThat(task.getErrorMessage()).isNotBlank()
            .contains("跳过")
            .doesNotContain(missingKey, offlineKey);
        assertThat(storageSourceMapper.selectById(online.getId()).getHealthStatus()).isEqualTo(HealthStatus.ONLINE);
    }

    private StorageSource insertLocalSource(String name, Path dir, HealthStatus status, int weight) {
        Instant now = nowMicros();
        StorageConfig config = StorageConfig.builder()
            .sourceType(StorageType.LOCAL)
            .basePath(dir.toString())
            .build();
        StorageSource source = new StorageSource();
        source.setName(name);
        source.setSourceType(StorageType.LOCAL);
        source.setBasePath(dir.toString());
        source.setEncryptedConfig(storageConfigCodec.encryptConfig(config));
        source.setTotalBytes(1024L * 1024L);
        source.setUsedBytes(0L);
        source.setPriorityWeight(weight);
        source.setHealthStatus(status);
        source.setCreatedAt(now);
        source.setUpdatedAt(now);
        storageSourceMapper.insert(source);
        return source;
    }

    private FileObject writeAndInsert(Path dir, Long sourceId, String key, byte[] content) throws IOException {
        Files.write(dir.resolve(key), content);
        return insertFileObject(sourceId, key, content.length);
    }

    private FileObject insertFileObject(Long sourceId, String key, long fileSize) {
        Instant now = nowMicros();
        FileObject fo = new FileObject();
        fo.setStorageSourceId(sourceId);
        fo.setObjectKey(key);
        fo.setFileSize(fileSize);
        fo.setMimeType("application/octet-stream");
        fo.setRefCount(1);
        fo.setCreatedAt(now);
        fo.setUpdatedAt(now);
        fileObjectMapper.insert(fo);
        return fo;
    }

    private VirtualNode insertDirNode(Long parentId, String name, VirtualNodeStatus status) {
        Instant now = nowMicros();
        VirtualNode dir = new VirtualNode();
        dir.setParentId(parentId);
        dir.setNodeType(VirtualNodeType.DIR);
        dir.setName(name);
        dir.setLogicalPath(buildPath(parentId, name));
        dir.setStatus(status);
        dir.setOriginalParentId(status == VirtualNodeStatus.RECYCLED ? 0L : null);
        dir.setDeletedAt(status == VirtualNodeStatus.RECYCLED ? now : null);
        dir.setCreatedAt(now);
        dir.setUpdatedAt(now);
        virtualNodeMapper.insert(dir);
        return dir;
    }

    private VirtualNode insertFileNode(Long parentId, String name, Long fileObjectId, VirtualNodeStatus status) {
        Instant now = nowMicros();
        VirtualNode file = new VirtualNode();
        file.setParentId(parentId);
        file.setNodeType(VirtualNodeType.FILE);
        file.setName(name);
        file.setLogicalPath(buildPath(parentId, name));
        file.setFileObjectId(fileObjectId);
        file.setStatus(status);
        file.setOriginalParentId(status == VirtualNodeStatus.RECYCLED ? 0L : null);
        file.setDeletedAt(status == VirtualNodeStatus.RECYCLED ? now : null);
        file.setCreatedAt(now);
        file.setUpdatedAt(now);
        virtualNodeMapper.insert(file);
        return file;
    }

    private String buildPath(Long parentId, String name) {
        if (parentId == 0L) {
            return "/" + name;
        }
        return virtualNodeMapper.selectById(parentId).getLogicalPath() + "/" + name;
    }

    private DedupTask insertRunningTask(Long scopeSourceId) {
        DedupTask task = new DedupTask();
        task.setScopeSourceId(scopeSourceId);
        task.setStatus(DedupTaskStatus.RUNNING);
        task.setScannedFiles(0);
        task.setL1Candidates(0);
        task.setL2Candidates(0);
        task.setDuplicateGroups(0);
        task.setReclaimableBytes(0L);
        task.setStartedAt(nowMicros());
        dedupTaskMapper.insert(task);
        createdTaskIds.add(task.getId());
        return task;
    }

    private void deleteFilesInDir(Path dir) throws IOException {
        try (var stream = Files.list(dir)) {
            for (Path path : stream.toList()) {
                Files.deleteIfExists(path);
            }
        }
    }

    private byte[] deterministicBytes(int size, long seed) {
        byte[] data = new byte[size];
        new Random(RANDOM_SEED + seed).nextBytes(data);
        return data;
    }

    private Instant nowMicros() {
        return Instant.now().truncatedTo(ChronoUnit.MICROS);
    }

    private void cleanUpTestData() {
        for (Long taskId : createdTaskIds) {
            jdbcTemplate.update("DELETE FROM dedup_task WHERE id = ?", taskId);
        }
        createdTaskIds.clear();
        jdbcTemplate.update(
            "DELETE FROM dedup_task WHERE scope_source_id IN (SELECT id FROM storage_source WHERE name LIKE ?) "
                + "OR id IN (SELECT DISTINCT dg.task_id FROM dedup_group dg "
                + "INNER JOIN dedup_group_item dgi ON dgi.group_id = dg.id "
                + "INNER JOIN virtual_node vn ON vn.id = dgi.virtual_node_id "
                + "WHERE vn.logical_path LIKE ?)",
            TEST_PREFIX + "%",
            "/" + TEST_PREFIX + "%"
        );
        jdbcTemplate.update("DELETE FROM virtual_node WHERE logical_path LIKE ?", "/" + TEST_PREFIX + "%");
        jdbcTemplate.update(
            "DELETE FROM file_object WHERE storage_source_id IN (SELECT id FROM storage_source WHERE name LIKE ?)",
            TEST_PREFIX + "%"
        );
        jdbcTemplate.update("DELETE FROM storage_source WHERE name LIKE ?", TEST_PREFIX + "%");
    }
}
