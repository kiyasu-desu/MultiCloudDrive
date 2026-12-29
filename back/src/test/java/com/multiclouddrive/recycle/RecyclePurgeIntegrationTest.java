package com.multiclouddrive.recycle;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.multiclouddrive.common.api.ErrorCode;
import com.multiclouddrive.source.mapper.StorageSourceMapper;
import com.multiclouddrive.storage.adapter.LocalStorageAdapter;
import com.multiclouddrive.storage.exception.StorageException;
import com.multiclouddrive.storage.model.HealthStatus;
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
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 虚拟回收站三阶段彻底物理销毁、引用计数校验、容量回退与清空回收站 PostgreSQL 集成测试
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class RecyclePurgeIntegrationTest {

    /**
     * 集成测试专用命名前缀（不含 SQL 通配符）
     */
    private static final String TEST_PREFIX = "recycle-prg-it-";

    /**
     * 软删除 REST 接口路径
     */
    private static final String SOFT_DELETE_API = "/api/v1/recycle/soft-delete";

    /**
     * 彻底物理销毁 REST 接口路径
     */
    private static final String PURGE_API = "/api/v1/recycle/purge";

    /**
     * 清空回收站 REST 接口路径
     */
    private static final String EMPTY_API = "/api/v1/recycle/empty";

    /**
     * 并发测试等待超时秒数
     */
    private static final long CONCURRENCY_TIMEOUT_SECONDS = 15L;

    /**
     * HTTP 200 状态码
     */
    private static final int HTTP_OK = 200;

    /**
     * 模拟 MVC 请求执行器
     */
    @Autowired
    private MockMvc mockMvc;

    /**
     * JSON 序列化与解析器
     */
    @Autowired
    private ObjectMapper objectMapper;

    /**
     * PostgreSQL 查询与清理工具
     */
    @Autowired
    private JdbcTemplate jdbcTemplate;

    /**
     * 虚拟节点表 Mapper
     */
    @Autowired
    private VirtualNodeMapper virtualNodeMapper;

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
     * 本地存储适配器监控 Bean（用于模拟阶段 2 远端 {@code 503}）
     */
    @MockitoSpyBean
    private LocalStorageAdapter localStorageAdapter;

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
     * 验证销毁链路全部 Mapper 操作：顶层回收 ID、子树对象预发现、锁行、解绑销毁、引用归零删行与非负容量回退
     *
     * @param tempDir JUnit 临时本地目录
     * @throws Exception MockMvc 或文件 IO 异常
     */
    @Test
    void shouldSupportPurgeMapperOperationsRefCountAndUsedBytesRollback(@TempDir Path tempDir) throws Exception {
        Files.writeString(tempDir.resolve("a.txt"), "01234567890123456789", StandardCharsets.UTF_8);
        long sourceId = createLocalSource(TEST_PREFIX + "mapper-src", tempDir);
        long dirId = createDirectory(0L, TEST_PREFIX + "dir");
        scanInto(sourceId, dirId, 1);

        long fileNodeId = findActiveNodeId(dirId, "a.txt");
        long fileObjectId = virtualNodeMapper.selectById(fileNodeId).getFileObjectId();
        jdbcTemplate.update("UPDATE file_object SET ref_count = 2 WHERE id = ?", fileObjectId);
        jdbcTemplate.update("UPDATE storage_source SET used_bytes = 50 WHERE id = ?", sourceId);
        softDelete(List.of(dirId));

        assertThat(virtualNodeMapper.selectTopLevelRecycledIds()).contains(dirId);
        assertThat(virtualNodeMapper.selectRecycledDescendantIds(List.of(dirId))).containsExactly(fileNodeId);
        assertThat(virtualNodeMapper.selectRecycledSubtreeFileObjectIds(List.of(dirId))).containsExactly(fileObjectId);
        assertThat(virtualNodeMapper.selectRecycledSubtreeFileObjectIdsAll(List.of(dirId)))
            .containsExactly(fileObjectId);
        assertThat(fileObjectMapper.selectStorageSourceIdsByFileObjectIds(List.of(fileObjectId)))
            .containsExactly(sourceId);
        assertThat(storageSourceMapper.selectByIdsForUpdate(List.of(sourceId))).hasSize(1);
        assertThat(fileObjectMapper.selectByIdsForUpdate(List.of(fileObjectId))).hasSize(1);

        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        assertThat(virtualNodeMapper.markPurged(fileNodeId, now)).isEqualTo(1);
        VirtualNode purged = virtualNodeMapper.selectById(fileNodeId);
        assertThat(purged.getStatus()).isEqualTo(VirtualNodeStatus.PURGED);
        assertThat(purged.getFileObjectId()).isNull();
        assertThat(virtualNodeMapper.markPurged(fileNodeId, now)).isZero();

        assertThat(fileObjectMapper.countNonPurgedVirtualNodes(fileObjectId)).isZero();
        assertThat(fileObjectMapper.decrementRefCount(fileObjectId, 1, now)).isEqualTo(1);
        assertThat(fileObjectMapper.selectById(fileObjectId).getRefCount()).isEqualTo(1);
        assertThat(fileObjectMapper.deleteIfZeroRefCount(fileObjectId)).isZero();

        assertThat(fileObjectMapper.decrementRefCount(fileObjectId, 1, now)).isEqualTo(1);
        assertThat(fileObjectMapper.deleteIfZeroRefCount(fileObjectId)).isEqualTo(1);
        assertThat(fileObjectMapper.selectById(fileObjectId)).isNull();

        assertThat(storageSourceMapper.decrementUsedBytes(sourceId, 20L, now)).isEqualTo(1);
        assertThat(storageSourceMapper.selectById(sourceId).getUsedBytes()).isEqualTo(30L);
        assertThat(storageSourceMapper.decrementUsedBytes(sourceId, 100L, now)).isEqualTo(1);
        assertThat(storageSourceMapper.selectById(sourceId).getUsedBytes()).isZero();
    }

    /**
     * 验证彻底销毁真实删除归零物理文件、保留共享引用文件与历史隔离文件并精确回退容量
     *
     * @param tempDir JUnit 临时本地目录
     * @throws Exception MockMvc 或文件 IO 异常
     */
    @Test
    void shouldPurgeDirectoryDeleteZeroRefPhysicalFilesKeepSharedRefAndReclaimBytes(
        @TempDir Path tempDir
    ) throws Exception {
        Path soloPath = Files.writeString(tempDir.resolve("solo.txt"), "s".repeat(15), StandardCharsets.UTF_8);
        Path subDir = Files.createDirectories(tempDir.resolve("sub"));
        Path innerPath = Files.writeString(subDir.resolve("inner.txt"), "i".repeat(25), StandardCharsets.UTF_8);
        Path sharedPath = Files.writeString(tempDir.resolve("shared.txt"), "h".repeat(30), StandardCharsets.UTF_8);
        Path oldPath = Files.writeString(tempDir.resolve("old.txt"), "o".repeat(10), StandardCharsets.UTF_8);

        long sourceId = createLocalSource(TEST_PREFIX + "disk-src", tempDir);
        long rootId = createDirectory(0L, TEST_PREFIX + "root");
        long docsId = createDirectory(rootId, "docs");
        long emptyDirId = createDirectory(rootId, "empty-dir");
        scanInto(sourceId, docsId, 4);

        long soloNodeId = findActiveNodeId(docsId, "solo.txt");
        long innerNodeId = findActiveNodeId(findActiveNodeId(docsId, "sub"), "inner.txt");
        long sharedNodeId = findActiveNodeId(docsId, "shared.txt");
        long oldNodeId = findActiveNodeId(docsId, "old.txt");

        long soloFoId = virtualNodeMapper.selectById(soloNodeId).getFileObjectId();
        long innerFoId = virtualNodeMapper.selectById(innerNodeId).getFileObjectId();
        long sharedFoId = virtualNodeMapper.selectById(sharedNodeId).getFileObjectId();
        long sharedCopyId = insertSharedCopy(rootId, "shared-copy.txt", "/" + TEST_PREFIX + "root/shared-copy.txt", sharedFoId);
        jdbcTemplate.update("UPDATE file_object SET ref_count = 2 WHERE id = ?", sharedFoId);

        softDelete(List.of(oldNodeId));
        softDelete(List.of(docsId, emptyDirId));
        jdbcTemplate.update("UPDATE storage_source SET used_bytes = 80 WHERE id = ?", sourceId);
        long usedBefore = storageSourceMapper.selectById(sourceId).getUsedBytes();

        String resp = mockMvc.perform(post(PURGE_API)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("nodeIds", List.of(docsId, emptyDirId)))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.purgedNodeCount").value(6))
            .andExpect(jsonPath("$.data.deletedPhysicalFileCount").value(2))
            .andExpect(jsonPath("$.data.reclaimedBytes").value(40))
            .andExpect(jsonPath("$.data.deferredPhysicalDeleteCount").value(0))
            .andReturn().getResponse().getContentAsString();
        assertThat(resp).doesNotContain("encryptedConfig", "objectKey");

        assertThat(Files.exists(soloPath)).isFalse();
        assertThat(Files.exists(innerPath)).isFalse();
        assertThat(fileObjectMapper.selectById(soloFoId)).isNull();
        assertThat(fileObjectMapper.selectById(innerFoId)).isNull();

        assertThat(Files.exists(sharedPath)).isTrue();
        assertThat(fileObjectMapper.selectById(sharedFoId).getRefCount()).isEqualTo(1);
        assertThat(virtualNodeMapper.selectById(sharedCopyId).getStatus()).isEqualTo(VirtualNodeStatus.ACTIVE);

        assertThat(Files.exists(oldPath)).isTrue();
        assertThat(virtualNodeMapper.selectById(oldNodeId).getStatus()).isEqualTo(VirtualNodeStatus.RECYCLED);
        assertThat(virtualNodeMapper.selectById(oldNodeId).getParentId()).isZero();
        assertThat(storageSourceMapper.selectById(sourceId).getUsedBytes()).isEqualTo(usedBefore - 40L);
    }

    /**
     * 验证归零销毁拦截 {@code OFFLINE}/{@code DISABLED} 存储源，并验证清空回收站幂等删盘
     *
     * @param tempDir JUnit 临时本地目录
     * @throws Exception MockMvc 或文件 IO 异常
     */
    @Test
    void shouldEmptyRecycleBinIdempotentlyAndRejectOfflineOrDisabledSourceOnZeroRefPurge(
        @TempDir Path tempDir
    ) throws Exception {
        Path targetPath = Files.writeString(tempDir.resolve("target.txt"), "t".repeat(12), StandardCharsets.UTF_8);
        long sourceId = createLocalSource(TEST_PREFIX + "empty-src", tempDir);
        long rootId = createDirectory(0L, TEST_PREFIX + "empty-root");
        scanInto(sourceId, rootId, 1);
        long targetNodeId = findActiveNodeId(rootId, "target.txt");
        softDelete(List.of(targetNodeId));

        jdbcTemplate.update("UPDATE storage_source SET health_status = 'OFFLINE' WHERE id = ?", sourceId);
        mockMvc.perform(post(PURGE_API)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("nodeIds", List.of(targetNodeId)))))
            .andExpect(status().isServiceUnavailable());
        assertThat(Files.exists(targetPath)).isTrue();
        assertThat(virtualNodeMapper.selectById(targetNodeId).getStatus()).isEqualTo(VirtualNodeStatus.RECYCLED);

        jdbcTemplate.update("UPDATE storage_source SET health_status = 'DISABLED' WHERE id = ?", sourceId);
        mockMvc.perform(post(PURGE_API)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("nodeIds", List.of(targetNodeId)))))
            .andExpect(status().isConflict());
        assertThat(Files.exists(targetPath)).isTrue();

        jdbcTemplate.update("UPDATE storage_source SET health_status = 'ONLINE' WHERE id = ?", sourceId);
        mockMvc.perform(post(EMPTY_API))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.deletedPhysicalFileCount").value(1))
            .andExpect(jsonPath("$.data.reclaimedBytes").value(12))
            .andExpect(jsonPath("$.data.deferredPhysicalDeleteCount").value(0));
        assertThat(Files.exists(targetPath)).isFalse();

        mockMvc.perform(post(EMPTY_API))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.purgedNodeCount").value(0))
            .andExpect(jsonPath("$.data.deletedPhysicalFileCount").value(0))
            .andExpect(jsonPath("$.data.reclaimedBytes").value(0))
            .andExpect(jsonPath("$.data.deferredPhysicalDeleteCount").value(0));
    }

    /**
     * 验证超过 200 项且跨分片共享 {@code ref_count = 2} 物理对象位于离线或停用源时，清空回收站在首片删盘前整体拦截
     *
     * @param tempDir JUnit 临时本地目录
     * @throws Exception MockMvc 或文件 IO 异常
     */
    @Test
    void shouldPrecheckCrossChunkSharedOfflineSourceBeforeEmptyPurge(@TempDir Path tempDir) throws Exception {
        Path sharedPath = Files.writeString(tempDir.resolve("cross.txt"), "x".repeat(16), StandardCharsets.UTF_8);
        long sourceId = createLocalSource(TEST_PREFIX + "cross-src", tempDir);
        long rootId = createDirectory(0L, TEST_PREFIX + "cross-root");
        scanInto(sourceId, rootId, 1);

        long firstFileId = findActiveNodeId(rootId, "cross.txt");
        long fileObjectId = virtualNodeMapper.selectById(firstFileId).getFileObjectId();
        softDelete(List.of(firstFileId));

        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        for (int i = 0; i < 200; i++) {
            VirtualNode pad = new VirtualNode();
            pad.setParentId(0L);
            pad.setNodeType(VirtualNodeType.DIR);
            pad.setName("pad-" + i);
            pad.setLogicalPath("/" + TEST_PREFIX + "pad-" + i);
            pad.setStatus(VirtualNodeStatus.RECYCLED);
            pad.setOriginalParentId(0L);
            pad.setDeletedAt(now);
            pad.setCreatedAt(now);
            pad.setUpdatedAt(now);
            virtualNodeMapper.insert(pad);
        }

        VirtualNode secondFile = new VirtualNode();
        secondFile.setParentId(0L);
        secondFile.setNodeType(VirtualNodeType.FILE);
        secondFile.setName("cross-copy.txt");
        secondFile.setLogicalPath("/" + TEST_PREFIX + "cross-copy.txt");
        secondFile.setFileObjectId(fileObjectId);
        secondFile.setStatus(VirtualNodeStatus.RECYCLED);
        secondFile.setOriginalParentId(0L);
        secondFile.setDeletedAt(now);
        secondFile.setCreatedAt(now);
        secondFile.setUpdatedAt(now);
        virtualNodeMapper.insert(secondFile);
        jdbcTemplate.update("UPDATE file_object SET ref_count = 2 WHERE id = ?", fileObjectId);

        jdbcTemplate.update("UPDATE storage_source SET health_status = 'OFFLINE' WHERE id = ?", sourceId);
        mockMvc.perform(post(EMPTY_API)).andExpect(status().isServiceUnavailable());
        assertThat(virtualNodeMapper.selectById(firstFileId).getStatus()).isEqualTo(VirtualNodeStatus.RECYCLED);
        assertThat(virtualNodeMapper.selectById(secondFile.getId()).getStatus()).isEqualTo(VirtualNodeStatus.RECYCLED);
        assertThat(fileObjectMapper.selectById(fileObjectId).getRefCount()).isEqualTo(2);
        assertThat(Files.exists(sharedPath)).isTrue();

        jdbcTemplate.update("UPDATE storage_source SET health_status = 'DISABLED' WHERE id = ?", sourceId);
        mockMvc.perform(post(EMPTY_API)).andExpect(status().isConflict());
        assertThat(virtualNodeMapper.selectById(firstFileId).getStatus()).isEqualTo(VirtualNodeStatus.RECYCLED);
        assertThat(virtualNodeMapper.selectById(secondFile.getId()).getStatus()).isEqualTo(VirtualNodeStatus.RECYCLED);
        assertThat(fileObjectMapper.selectById(fileObjectId).getRefCount()).isEqualTo(2);
        assertThat(Files.exists(sharedPath)).isTrue();
    }

    /**
     * 验证双线程并发彻底销毁共享同一 {@code file_object (ref_count = 2)} 的不同顶层回收条目时无死锁且仅删盘扣容一次
     *
     * @param tempDir JUnit 临时本地目录
     * @throws Exception MockMvc、并发或文件 IO 异常
     */
    @Test
    void shouldSerializeConcurrentPurgesSharingFileObjectWithoutDeadlock(@TempDir Path tempDir) throws Exception {
        long fileBytes = 32L;
        Path sharedPath = Files.writeString(tempDir.resolve("race-shared.txt"), "r".repeat(32), StandardCharsets.UTF_8);
        long sourceId = createLocalSource(TEST_PREFIX + "race-src", tempDir);
        long rootId = createDirectory(0L, TEST_PREFIX + "race-root");
        scanInto(sourceId, rootId, 1);

        long nodeA = findActiveNodeId(rootId, "race-shared.txt");
        long fileObjectId = virtualNodeMapper.selectById(nodeA).getFileObjectId();
        long nodeB = insertSharedCopy(rootId, "race-shared-b.txt", "/" + TEST_PREFIX + "race-root/race-shared-b.txt", fileObjectId);
        jdbcTemplate.update("UPDATE file_object SET ref_count = 2 WHERE id = ?", fileObjectId);
        jdbcTemplate.update(
            "UPDATE storage_source SET health_status = 'ONLINE', used_bytes = ? WHERE id = ?",
            fileBytes, sourceId
        );
        softDelete(List.of(nodeA, nodeB));

        String bodyA = objectMapper.writeValueAsString(Map.of("nodeIds", List.of(nodeA)));
        String bodyB = objectMapper.writeValueAsString(Map.of("nodeIds", List.of(nodeB)));
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger statusA = new AtomicInteger();
        AtomicInteger statusB = new AtomicInteger();
        AtomicInteger deletedSum = new AtomicInteger();
        AtomicReference<Long> reclaimedSum = new AtomicReference<>(0L);
        AtomicReference<Throwable> error = new AtomicReference<>();

        Thread threadA = new Thread(() -> runPurgeConcurrently(bodyA, ready, start, statusA, deletedSum, reclaimedSum, error), "recycle-prg-a");
        Thread threadB = new Thread(() -> runPurgeConcurrently(bodyB, ready, start, statusB, deletedSum, reclaimedSum, error), "recycle-prg-b");
        threadA.start();
        threadB.start();

        assertThat(ready.await(CONCURRENCY_TIMEOUT_SECONDS, TimeUnit.SECONDS)).isTrue();
        start.countDown();
        threadA.join(TimeUnit.SECONDS.toMillis(CONCURRENCY_TIMEOUT_SECONDS));
        threadB.join(TimeUnit.SECONDS.toMillis(CONCURRENCY_TIMEOUT_SECONDS));

        assertThat(threadA.isAlive()).isFalse();
        assertThat(threadB.isAlive()).isFalse();
        assertThat(error.get()).isNull();
        assertThat(statusA.get()).isEqualTo(HTTP_OK);
        assertThat(statusB.get()).isEqualTo(HTTP_OK);
        assertThat(deletedSum.get()).isEqualTo(1);
        assertThat(reclaimedSum.get()).isEqualTo(fileBytes);
        assertThat(Files.exists(sharedPath)).isFalse();
        assertThat(fileObjectMapper.selectById(fileObjectId)).isNull();
        assertThat(storageSourceMapper.selectById(sourceId).getUsedBytes()).isZero();
    }

    /**
     * 验证阶段 2 物理删盘抛出 {@code 503 STORAGE_UNAVAILABLE} 时静默降级 {@code ONLINE -> DEGRADED}、
     * 保留 {@code ref_count = 0} 的 {@code file_object} 记录且不误扣 {@code used_bytes}
     *
     * @param tempDir JUnit 临时本地目录
     * @throws Exception MockMvc 或文件 IO 异常
     */
    @Test
    void shouldDegradeOnlineSourceToDegradedAndKeepZeroRefObjectOnPhaseTwo503(@TempDir Path tempDir) throws Exception {
        long fileBytes = 24L;
        Path diskPath = Files.writeString(tempDir.resolve("s503.txt"), "5".repeat(24), StandardCharsets.UTF_8);
        long sourceId = createLocalSource(TEST_PREFIX + "s503-src", tempDir);
        long rootId = createDirectory(0L, TEST_PREFIX + "s503-root");
        scanInto(sourceId, rootId, 1);

        long nodeId = findActiveNodeId(rootId, "s503.txt");
        long fileObjectId = virtualNodeMapper.selectById(nodeId).getFileObjectId();
        String objectKey = fileObjectMapper.selectById(fileObjectId).getObjectKey();
        jdbcTemplate.update(
            "UPDATE storage_source SET health_status = 'ONLINE', used_bytes = ? WHERE id = ?",
            fileBytes, sourceId
        );
        softDelete(List.of(nodeId));

        doThrow(new StorageException(ErrorCode.STORAGE_UNAVAILABLE, "simulated 503"))
            .when(localStorageAdapter).delete(any(), eq(objectKey));
        try {
            mockMvc.perform(post(PURGE_API)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(objectMapper.writeValueAsString(Map.of("nodeIds", List.of(nodeId)))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.purgedNodeCount").value(1))
                .andExpect(jsonPath("$.data.deletedPhysicalFileCount").value(0))
                .andExpect(jsonPath("$.data.reclaimedBytes").value(0))
                .andExpect(jsonPath("$.data.deferredPhysicalDeleteCount").value(1));
        } finally {
            reset(localStorageAdapter);
        }

        VirtualNode purgedNode = virtualNodeMapper.selectById(nodeId);
        assertThat(purgedNode.getStatus()).isEqualTo(VirtualNodeStatus.PURGED);
        assertThat(purgedNode.getFileObjectId()).isNull();
        assertThat(fileObjectMapper.selectById(fileObjectId).getRefCount()).isZero();
        assertThat(Files.exists(diskPath)).isTrue();
        assertThat(storageSourceMapper.selectById(sourceId).getUsedBytes()).isEqualTo(fileBytes);
        assertThat(storageSourceMapper.selectById(sourceId).getHealthStatus()).isEqualTo(HealthStatus.DEGRADED);
    }

    private void runPurgeConcurrently(
        String body,
        CountDownLatch ready,
        CountDownLatch start,
        AtomicInteger statusHolder,
        AtomicInteger deletedSum,
        AtomicReference<Long> reclaimedSum,
        AtomicReference<Throwable> errorHolder
    ) {
        ready.countDown();
        try {
            if (!start.await(CONCURRENCY_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                errorHolder.compareAndSet(null, new AssertionError("并发测试发令超时"));
                return;
            }
            var response = mockMvc.perform(post(PURGE_API)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(body))
                .andReturn().getResponse();
            statusHolder.set(response.getStatus());
            if (response.getStatus() == HTTP_OK) {
                var data = objectMapper.readTree(response.getContentAsString()).path("data");
                deletedSum.addAndGet(data.path("deletedPhysicalFileCount").asInt());
                reclaimedSum.updateAndGet(v -> v + data.path("reclaimedBytes").asLong());
            }
        } catch (Throwable ex) {
            errorHolder.compareAndSet(null, ex);
        }
    }

    private long insertSharedCopy(long parentId, String name, String path, long fileObjectId) {
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        VirtualNode copy = new VirtualNode();
        copy.setParentId(parentId);
        copy.setNodeType(VirtualNodeType.FILE);
        copy.setName(name);
        copy.setLogicalPath(path);
        copy.setFileObjectId(fileObjectId);
        copy.setStatus(VirtualNodeStatus.ACTIVE);
        copy.setCreatedAt(now);
        copy.setUpdatedAt(now);
        virtualNodeMapper.insert(copy);
        return copy.getId();
    }

    private void softDelete(List<Long> nodeIds) throws Exception {
        mockMvc.perform(post(SOFT_DELETE_API)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("nodeIds", nodeIds))))
            .andExpect(status().isOk());
    }

    private void scanInto(long sourceId, long targetParentId, int expectedImported) throws Exception {
        mockMvc.perform(post("/api/v1/sources/{id}/scan", sourceId)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("targetParentId", targetParentId))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.importedFiles").value(expectedImported));
    }

    private long createDirectory(long parentId, String name) throws Exception {
        String resp = mockMvc.perform(post("/api/v1/vfs/mkdir")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("parentId", parentId, "name", name))))
            .andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString();
        return objectMapper.readTree(resp).path("data").path("id").asLong();
    }

    private long createLocalSource(String name, Path dir) throws Exception {
        String resp = mockMvc.perform(post("/api/v1/sources")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "name", name, "sourceType", "LOCAL", "basePath", dir.toString(), "priorityWeight", 50
                ))))
            .andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString();
        return objectMapper.readTree(resp).path("data").path("id").asLong();
    }

    private long findActiveNodeId(long parentId, String name) {
        Long id = jdbcTemplate.queryForObject(
            "SELECT id FROM virtual_node WHERE parent_id = ? AND name = ? AND status = 'ACTIVE'",
            Long.class, parentId, name
        );
        return id != null ? id : -1L;
    }

    private void cleanUpTestData() {
        jdbcTemplate.update(
            "DELETE FROM virtual_node WHERE file_object_id IN ("
                + "SELECT id FROM file_object WHERE storage_source_id IN ("
                + "SELECT id FROM storage_source WHERE name LIKE ?))",
            TEST_PREFIX + "%"
        );
        jdbcTemplate.update("DELETE FROM virtual_node WHERE logical_path LIKE ?", "/" + TEST_PREFIX + "%");
        jdbcTemplate.update(
            "DELETE FROM file_object WHERE storage_source_id IN (SELECT id FROM storage_source WHERE name LIKE ?)",
            TEST_PREFIX + "%"
        );
        jdbcTemplate.update("DELETE FROM storage_source WHERE name LIKE ?", TEST_PREFIX + "%");
    }
}
