package com.multiclouddrive.recycle;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.multiclouddrive.snapshot.entity.OperationSnapshot;
import com.multiclouddrive.snapshot.mapper.OperationSnapshotMapper;
import com.multiclouddrive.snapshot.model.OperationType;
import com.multiclouddrive.snapshot.model.SnapshotStatus;
import com.multiclouddrive.vfs.entity.VirtualNode;
import com.multiclouddrive.vfs.mapper.VirtualNodeMapper;
import com.multiclouddrive.vfs.model.VirtualNodeStatus;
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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 虚拟回收站还原锁行、状态更新、路径级联与快照端到端 PostgreSQL 集成测试
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class RecycleRestoreIntegrationTest {

    /**
     * 集成测试专用命名前缀（不含 SQL 通配符）
     */
    private static final String TEST_PREFIX = "recycle-rst-it-";

    /**
     * 软删除接口路径
     */
    private static final String SOFT_DELETE_API = "/api/v1/recycle/soft-delete";

    /**
     * 回收站还原接口路径
     */
    private static final String RESTORE_API = "/api/v1/recycle/restore";

    /**
     * 回收站彻底销毁接口路径
     */
    private static final String PURGE_API = "/api/v1/recycle/purge";

    /**
     * VFS 接口基础路径
     */
    private static final String VFS_API = "/api/v1/vfs";

    /**
     * 并发测试等待超时秒数
     */
    private static final long CONCURRENCY_TIMEOUT_SECONDS = 15L;

    /**
     * HTTP 状态码常量
     */
    private static final int HTTP_OK = 200;

    /**
     * HTTP 404 状态码常量
     */
    private static final int HTTP_NOT_FOUND = 404;

    /**
     * HTTP 409 状态码常量
     */
    private static final int HTTP_CONFLICT = 409;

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
     * 操作快照表 Mapper
     */
    @Autowired
    private OperationSnapshotMapper snapshotMapper;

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
     * 验证递归锁行精准包含回收子树与目标活跃祖先链，且 {@code markRestored} 仅作用于 {@code RECYCLED} 节点
     *
     * @param tempDir JUnit 临时本地目录
     * @throws Exception MockMvc 或文件 IO 异常
     */
    @Test
    void shouldLockRecycledSubtreesAndActiveTargetAncestorsAndMarkRestored(@TempDir Path tempDir) throws Exception {
        Files.writeString(tempDir.resolve("old.txt"), "old", StandardCharsets.UTF_8);
        Path subDirPath = Files.createDirectories(tempDir.resolve("sub"));
        Files.writeString(subDirPath.resolve("active.txt"), "active", StandardCharsets.UTF_8);

        long sourceId = createLocalSource(TEST_PREFIX + "local", tempDir);
        long workId = createDirectory(0L, TEST_PREFIX + "work");
        long docsId = createDirectory(workId, "docs");
        long destId = createDirectory(0L, TEST_PREFIX + "dest");
        long innerId = createDirectory(destId, "inner");
        scanInto(sourceId, docsId, 2);

        long oldId = findActiveNodeId(docsId, "old.txt");
        long subId = findActiveNodeId(docsId, "sub");
        long activeId = findActiveNodeId(subId, "active.txt");
        softDelete(List.of(oldId));
        softDelete(List.of(docsId));

        List<VirtualNode> defaultLocked = virtualNodeMapper.selectRecycledSubtreesForUpdate(List.of(docsId), null);
        assertThat(defaultLocked).extracting(VirtualNode::getId).isSorted()
            .containsExactlyInAnyOrder(workId, docsId, subId, activeId)
            .doesNotContain(oldId, destId, innerId);

        List<VirtualNode> explicitLocked = virtualNodeMapper.selectRecycledSubtreesForUpdate(List.of(docsId), innerId);
        assertThat(explicitLocked).extracting(VirtualNode::getId).isSorted()
            .containsExactlyInAnyOrder(destId, innerId, docsId, subId, activeId)
            .doesNotContain(workId, oldId);

        List<VirtualNode> rootLocked = virtualNodeMapper.selectRecycledSubtreesForUpdate(List.of(docsId), 0L);
        assertThat(rootLocked).extracting(VirtualNode::getId).isSorted()
            .containsExactlyInAnyOrder(docsId, subId, activeId);

        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        String newPath = "/" + TEST_PREFIX + "work/docs";
        assertThat(virtualNodeMapper.markRestored(docsId, workId, newPath, now)).isEqualTo(1);
        VirtualNode restored = virtualNodeMapper.selectById(docsId);
        assertThat(restored.getStatus()).isEqualTo(VirtualNodeStatus.ACTIVE);
        assertThat(restored.getParentId()).isEqualTo(workId);
        assertThat(restored.getLogicalPath()).isEqualTo(newPath);
        assertThat(restored.getOriginalParentId()).isNull();
        assertThat(restored.getDeletedAt()).isNull();
        assertThat(restored.getUpdatedAt()).isEqualTo(now);
        assertThat(virtualNodeMapper.markRestored(docsId, workId, newPath, now)).isZero();
    }

    /**
     * 验证父目录改名后还原目录按实时父路径重算全子树、隔离历史回收文件并记录 {@code RESTORE} 快照
     *
     * @param tempDir JUnit 临时本地目录
     * @throws Exception MockMvc 或文件 IO 异常
     */
    @Test
    void shouldRestoreToRenamedOriginalParentCascadePathIsolateOldFileAndPersistSnapshot(
        @TempDir Path tempDir
    ) throws Exception {
        Files.writeString(tempDir.resolve("old.txt"), "old", StandardCharsets.UTF_8);
        Files.writeString(tempDir.resolve("keep.txt"), "keep", StandardCharsets.UTF_8);
        Path subDirPath = Files.createDirectories(tempDir.resolve("sub"));
        Files.writeString(subDirPath.resolve("active.txt"), "active", StandardCharsets.UTF_8);

        long sourceId = createLocalSource(TEST_PREFIX + "ren-src", tempDir);
        long workId = createDirectory(0L, TEST_PREFIX + "work");
        long docsId = createDirectory(workId, "docs");
        scanInto(sourceId, docsId, 3);

        long oldId = findActiveNodeId(docsId, "old.txt");
        long keepId = findActiveNodeId(docsId, "keep.txt");
        long subId = findActiveNodeId(docsId, "sub");
        long activeId = findActiveNodeId(subId, "active.txt");
        softDelete(List.of(oldId));
        softDelete(List.of(docsId));

        mockMvc.perform(patch(VFS_API + "/rename")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("nodeId", workId, "newName", TEST_PREFIX + "work-new"))))
            .andExpect(status().isOk());

        String resp = mockMvc.perform(post(RESTORE_API)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("nodeIds", List.of(docsId)))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.restoredCount").value(1))
            .andExpect(jsonPath("$.data.cascadedDescendantCount").value(3))
            .andExpect(jsonPath("$.data.fallbackToRootCount").value(0))
            .andExpect(jsonPath("$.data.items[0].logicalPath").value("/" + TEST_PREFIX + "work-new/docs"))
            .andExpect(jsonPath("$.data.items[0].fallbackToRoot").value(false))
            .andReturn().getResponse().getContentAsString();
        assertThat(resp).doesNotContain("encryptedConfig", "objectKey");

        String basePath = "/" + TEST_PREFIX + "work-new/docs";
        assertThat(virtualNodeMapper.selectById(docsId).getLogicalPath()).isEqualTo(basePath);
        assertThat(virtualNodeMapper.selectById(docsId).getOriginalParentId()).isNull();
        assertThat(virtualNodeMapper.selectById(docsId).getDeletedAt()).isNull();
        assertThat(virtualNodeMapper.selectById(keepId).getLogicalPath()).isEqualTo(basePath + "/keep.txt");
        assertThat(virtualNodeMapper.selectById(subId).getLogicalPath()).isEqualTo(basePath + "/sub");
        assertThat(virtualNodeMapper.selectById(activeId).getLogicalPath()).isEqualTo(basePath + "/sub/active.txt");

        VirtualNode isolatedOld = virtualNodeMapper.selectById(oldId);
        assertThat(isolatedOld.getStatus()).isEqualTo(VirtualNodeStatus.RECYCLED);
        assertThat(isolatedOld.getParentId()).isZero();

        String batchId = objectMapper.readTree(resp).path("data").path("batchId").asText();
        List<OperationSnapshot> snapshots = snapshotMapper.selectByBatchId(batchId);
        assertThat(snapshots).hasSize(1);
        assertThat(snapshots.getFirst().getOpType()).isEqualTo(OperationType.RESTORE);
        assertThat(snapshots.getFirst().getStatus()).isEqualTo(SnapshotStatus.COMMITTED);
        assertThat(snapshots.getFirst().getAfterState().logicalPath()).isEqualTo(basePath);
    }

    /**
     * 验证原父目录失效回退根目录、显式指定目录还原及非顶层回收子项拦截
     *
     * @param tempDir JUnit 临时本地目录
     * @throws Exception MockMvc 或文件 IO 异常
     */
    @Test
    void shouldFallbackToRootWhenOriginalParentRecycledAndSupportExplicitTargetDirectory(
        @TempDir Path tempDir
    ) throws Exception {
        Files.writeString(tempDir.resolve("child.txt"), "child", StandardCharsets.UTF_8);
        long sourceId = createLocalSource(TEST_PREFIX + "fb-src", tempDir);
        long workId = createDirectory(0L, TEST_PREFIX + "fb-work");
        long parentId = createDirectory(workId, "parent");
        long nestedId = createDirectory(parentId, "nested");
        long destId = createDirectory(0L, TEST_PREFIX + "fb-dest");
        scanInto(sourceId, parentId, 1);

        long childFileId = findActiveNodeId(parentId, "child.txt");
        softDelete(List.of(childFileId));
        softDelete(List.of(parentId));

        mockMvc.perform(post(RESTORE_API)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("nodeIds", List.of(nestedId)))))
            .andExpect(status().isBadRequest());

        mockMvc.perform(post(RESTORE_API)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("nodeIds", List.of(childFileId)))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.fallbackToRootCount").value(1))
            .andExpect(jsonPath("$.data.items[0].parentId").value(0))
            .andExpect(jsonPath("$.data.items[0].logicalPath").value("/child.txt"))
            .andExpect(jsonPath("$.data.items[0].fallbackToRoot").value(true));

        softDelete(List.of(childFileId));
        mockMvc.perform(post(RESTORE_API)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("nodeIds", List.of(childFileId), "targetParentId", destId))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.fallbackToRootCount").value(0))
            .andExpect(jsonPath("$.data.items[0].parentId").value(destId))
            .andExpect(jsonPath("$.data.items[0].logicalPath").value("/" + TEST_PREFIX + "fb-dest/child.txt"));
    }

    /**
     * 验证批次还原遇到重名冲突时整体返回 409 且无脏状态与脏快照
     *
     * @throws Exception MockMvc 执行异常
     */
    @Test
    void shouldRollbackAtomicallyOnRestoreNameConflict() throws Exception {
        long workId = createDirectory(0L, TEST_PREFIX + "conf-work");
        long okDir = createDirectory(workId, "ok-dir");
        long dupDir = createDirectory(workId, "dup-dir");
        softDelete(List.of(okDir, dupDir));
        createDirectory(workId, "dup-dir");

        mockMvc.perform(post(RESTORE_API)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("nodeIds", List.of(okDir, dupDir)))))
            .andExpect(status().isConflict());

        assertThat(virtualNodeMapper.selectById(okDir).getStatus()).isEqualTo(VirtualNodeStatus.RECYCLED);
        assertThat(virtualNodeMapper.selectById(dupDir).getStatus()).isEqualTo(VirtualNodeStatus.RECYCLED);
        assertThat(snapshotMapper.selectByTargetNodeId(okDir))
            .allMatch(s -> s.getOpType() != OperationType.RESTORE);
    }

    /**
     * 验证并发对同一回收目录执行还原与彻底销毁时无死锁且不产生孤儿 {@code RECYCLED} 子节点
     *
     * @param tempDir JUnit 临时本地目录
     * @throws Exception MockMvc、并发或文件 IO 异常
     */
    @Test
    void shouldSerializeConcurrentRestoreAndPurgeOnDirectoryWithoutOrphans(@TempDir Path tempDir) throws Exception {
        Files.writeString(tempDir.resolve("inside.txt"), "inside", StandardCharsets.UTF_8);
        long sourceId = createLocalSource(TEST_PREFIX + "race-rp-src", tempDir);
        long workId = createDirectory(0L, TEST_PREFIX + "race-rp-work");
        long docsId = createDirectory(workId, "docs");
        scanInto(sourceId, docsId, 1);
        long childId = findActiveNodeId(docsId, "inside.txt");
        softDelete(List.of(docsId));

        String restoreBody = objectMapper.writeValueAsString(Map.of("nodeIds", List.of(docsId)));
        String purgeBody = objectMapper.writeValueAsString(Map.of("nodeIds", List.of(docsId)));
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger restoreStatus = new AtomicInteger();
        AtomicInteger purgeStatus = new AtomicInteger();
        AtomicReference<Throwable> error = new AtomicReference<>();

        Thread restoreThread = new Thread(
            () -> runPostConcurrently(RESTORE_API, restoreBody, ready, start, restoreStatus, error),
            "recycle-rst-race-restore"
        );
        Thread purgeThread = new Thread(
            () -> runPostConcurrently(PURGE_API, purgeBody, ready, start, purgeStatus, error),
            "recycle-rst-race-purge"
        );
        restoreThread.start();
        purgeThread.start();

        assertThat(ready.await(CONCURRENCY_TIMEOUT_SECONDS, TimeUnit.SECONDS)).isTrue();
        start.countDown();
        restoreThread.join(TimeUnit.SECONDS.toMillis(CONCURRENCY_TIMEOUT_SECONDS));
        purgeThread.join(TimeUnit.SECONDS.toMillis(CONCURRENCY_TIMEOUT_SECONDS));

        assertThat(restoreThread.isAlive()).isFalse();
        assertThat(purgeThread.isAlive()).isFalse();
        assertThat(error.get()).isNull();

        List<Integer> statuses = List.of(restoreStatus.get(), purgeStatus.get());
        assertThat(statuses).contains(HTTP_OK);
        int otherStatus = restoreStatus.get() == HTTP_OK ? purgeStatus.get() : restoreStatus.get();
        assertThat(otherStatus).isIn(HTTP_NOT_FOUND, HTTP_CONFLICT);

        VirtualNode finalDir = virtualNodeMapper.selectById(docsId);
        VirtualNode finalChild = virtualNodeMapper.selectById(childId);
        assertThat(finalDir.getStatus()).isIn(VirtualNodeStatus.ACTIVE, VirtualNodeStatus.PURGED);
        assertThat(finalChild.getStatus()).isEqualTo(finalDir.getStatus());
    }

    /**
     * 验证并发移动原父目录期间执行缺省还原时无死锁，且不得错误回退至根目录 {@code /}
     *
     * @param tempDir JUnit 临时本地目录
     * @throws Exception MockMvc、并发或文件 IO 异常
     */
    @Test
    void shouldPreventFalseRootFallbackWhenOriginalParentMovedConcurrently(@TempDir Path tempDir) throws Exception {
        Files.writeString(tempDir.resolve("f.txt"), "data", StandardCharsets.UTF_8);
        long sourceId = createLocalSource(TEST_PREFIX + "race-mv-src", tempDir);
        long workId = createDirectory(0L, TEST_PREFIX + "race-mv-work");
        long archiveId = createDirectory(0L, TEST_PREFIX + "race-mv-archive");
        scanInto(sourceId, workId, 1);
        long fileId = findActiveNodeId(workId, "f.txt");
        softDelete(List.of(fileId));

        String restoreBody = objectMapper.writeValueAsString(Map.of("nodeIds", List.of(fileId)));
        String moveBody = objectMapper.writeValueAsString(Map.of("nodeIds", List.of(workId), "targetParentId", archiveId));
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger restoreStatus = new AtomicInteger();
        AtomicInteger moveStatus = new AtomicInteger();
        AtomicReference<Throwable> error = new AtomicReference<>();

        Thread restoreThread = new Thread(
            () -> runPostConcurrently(RESTORE_API, restoreBody, ready, start, restoreStatus, error),
            "recycle-rst-race-fb"
        );
        Thread moveThread = new Thread(
            () -> runPatchConcurrently(VFS_API + "/move", moveBody, ready, start, moveStatus, error),
            "recycle-rst-race-mv"
        );
        restoreThread.start();
        moveThread.start();

        assertThat(ready.await(CONCURRENCY_TIMEOUT_SECONDS, TimeUnit.SECONDS)).isTrue();
        start.countDown();
        restoreThread.join(TimeUnit.SECONDS.toMillis(CONCURRENCY_TIMEOUT_SECONDS));
        moveThread.join(TimeUnit.SECONDS.toMillis(CONCURRENCY_TIMEOUT_SECONDS));

        assertThat(restoreThread.isAlive()).isFalse();
        assertThat(moveThread.isAlive()).isFalse();
        assertThat(error.get()).isNull();
        assertThat(moveStatus.get()).isIn(HTTP_OK, HTTP_CONFLICT);
        assertThat(restoreStatus.get()).isIn(HTTP_OK, HTTP_CONFLICT);
        assertThat(List.of(moveStatus.get(), restoreStatus.get())).contains(HTTP_OK);

        VirtualNode finalWork = virtualNodeMapper.selectById(workId);
        VirtualNode finalFile = virtualNodeMapper.selectById(fileId);
        if (restoreStatus.get() == HTTP_OK) {
            assertThat(finalFile.getStatus()).isEqualTo(VirtualNodeStatus.ACTIVE);
            assertThat(finalFile.getParentId()).isEqualTo(workId);
            if (moveStatus.get() == HTTP_OK) {
                assertThat(finalWork.getParentId()).isEqualTo(archiveId);
                assertThat(finalFile.getLogicalPath()).startsWith("/" + TEST_PREFIX + "race-mv-archive/");
            } else {
                assertThat(finalWork.getParentId()).isZero();
                assertThat(finalFile.getLogicalPath()).isEqualTo("/" + TEST_PREFIX + "race-mv-work/f.txt");
            }
        } else {
            assertThat(moveStatus.get()).isEqualTo(HTTP_OK);
            assertThat(finalWork.getParentId()).isEqualTo(archiveId);
            assertThat(finalFile.getStatus()).isEqualTo(VirtualNodeStatus.RECYCLED);
            assertThat(finalFile.getParentId()).isZero();
        }
    }

    private void runPostConcurrently(
        String url,
        String body,
        CountDownLatch ready,
        CountDownLatch start,
        AtomicInteger statusHolder,
        AtomicReference<Throwable> errorHolder
    ) {
        ready.countDown();
        try {
            if (!start.await(CONCURRENCY_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                errorHolder.compareAndSet(null, new AssertionError("并发测试发令超时"));
                return;
            }
            int code = mockMvc.perform(post(url)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(body))
                .andReturn().getResponse().getStatus();
            statusHolder.set(code);
        } catch (Throwable ex) {
            errorHolder.compareAndSet(null, ex);
        }
    }

    private void runPatchConcurrently(
        String url,
        String body,
        CountDownLatch ready,
        CountDownLatch start,
        AtomicInteger statusHolder,
        AtomicReference<Throwable> errorHolder
    ) {
        ready.countDown();
        try {
            if (!start.await(CONCURRENCY_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                errorHolder.compareAndSet(null, new AssertionError("并发测试发令超时"));
                return;
            }
            int code = mockMvc.perform(patch(url)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(body))
                .andReturn().getResponse().getStatus();
            statusHolder.set(code);
        } catch (Throwable ex) {
            errorHolder.compareAndSet(null, ex);
        }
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
        String resp = mockMvc.perform(post(VFS_API + "/mkdir")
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
