package com.multiclouddrive.recycle;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.multiclouddrive.recycle.dto.RecycleSoftDeleteResponse;
import com.multiclouddrive.recycle.service.RecycleSoftDeleteService;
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
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 批量软删除、目录级联隔离、快照落库与并发防死锁端到端集成测试
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class RecycleSoftDeleteIntegrationTest {

    /**
     * 集成测试专用命名前缀（不含 SQL 通配符）
     */
    private static final String TEST_PREFIX = "recycle-del-it-";

    /**
     * 软删除 REST 接口路径
     */
    private static final String SOFT_DELETE_API = "/api/v1/recycle/soft-delete";

    /**
     * VFS 接口基础路径
     */
    private static final String VFS_API = "/api/v1/vfs";

    /**
     * 存储源集合接口路径
     */
    private static final String SOURCES_API = "/api/v1/sources";

    /**
     * 存量扫描接口路径模板
     */
    private static final String SOURCE_SCAN_API = "/api/v1/sources/{id}/scan";

    /**
     * 并发测试等待超时时间（秒）
     */
    private static final long CONCURRENCY_TIMEOUT_SECONDS = 15L;

    /**
     * 测试用不存在的虚拟节点主键 ID
     */
    private static final long NON_EXISTENT_NODE_ID = 9_999_999_999L;

    /**
     * HTTP 200 状态码常量
     */
    private static final int HTTP_OK = 200;

    /**
     * HTTP 404 状态码常量
     */
    private static final int HTTP_NOT_FOUND = 404;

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
     * 软删除服务（验证 {@code DEDUP_CLEAN} 复用入口）
     */
    @Autowired
    private RecycleSoftDeleteService recycleSoftDeleteService;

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
     * 验证目录级联软删除隔离历史已回收文件、保留物理文件与引用计数并写入精确快照
     *
     * @param tempDir JUnit 临时本地目录
     * @throws Exception MockMvc 或文件 IO 异常
     */
    @Test
    void shouldSoftDeleteDirectoryCascadeActiveSubtreeIsolateHistoricalRecycledFileAndPersistSnapshot(
        @TempDir Path tempDir
    ) throws Exception {
        Path oldFile = Files.writeString(tempDir.resolve("old.txt"), "historical", StandardCharsets.UTF_8);
        Path keepFile = Files.writeString(tempDir.resolve("keep.txt"), "keep", StandardCharsets.UTF_8);
        Path subPath = Files.createDirectories(tempDir.resolve("sub"));
        Path activeFile = Files.writeString(subPath.resolve("active.txt"), "active", StandardCharsets.UTF_8);

        long sourceId = createLocalSource(TEST_PREFIX + "local", tempDir);
        long rootId = createDirectory(0L, TEST_PREFIX + "root");
        long docsId = createDirectory(rootId, "docs");
        long siblingId = createDirectory(rootId, "sibling");

        mockMvc.perform(post(SOURCE_SCAN_API, sourceId)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("targetParentId", docsId))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.importedFiles").value(3));

        long oldNodeId = findActiveNodeId(docsId, "old.txt");
        long keepNodeId = findActiveNodeId(docsId, "keep.txt");
        long subDirId = findActiveNodeId(docsId, "sub");
        long activeNodeId = findActiveNodeId(subDirId, "active.txt");

        // 先单独软删除 old.txt
        mockMvc.perform(post(SOFT_DELETE_API)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("nodeIds", List.of(oldNodeId)))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.affectedCount").value(1))
            .andExpect(jsonPath("$.data.cascadedDescendantCount").value(0));

        VirtualNode oldAfterFirstDelete = virtualNodeMapper.selectById(oldNodeId);
        Instant oldDeletedAt = oldAfterFirstDelete.getDeletedAt();
        assertThat(oldAfterFirstDelete.getStatus()).isEqualTo(VirtualNodeStatus.RECYCLED);
        assertThat(oldAfterFirstDelete.getParentId()).isZero();
        assertThat(oldAfterFirstDelete.getOriginalParentId()).isEqualTo(docsId);
        assertThat(queryRefCount(oldAfterFirstDelete.getFileObjectId())).isEqualTo(1);
        assertThat(Files.exists(oldFile)).isTrue();

        // 再软删除父目录 docs
        String resp = mockMvc.perform(post(SOFT_DELETE_API)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("nodeIds", List.of(docsId)))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value(HTTP_OK))
            .andExpect(jsonPath("$.data.affectedCount").value(1))
            .andExpect(jsonPath("$.data.cascadedDescendantCount").value(3))
            .andReturn().getResponse().getContentAsString();

        assertThat(resp).doesNotContain("encryptedConfig", "objectKey");
        String batchId = objectMapper.readTree(resp).path("data").path("batchId").asText();

        VirtualNode docsNode = virtualNodeMapper.selectById(docsId);
        VirtualNode subNode = virtualNodeMapper.selectById(subDirId);
        VirtualNode keepNode = virtualNodeMapper.selectById(keepNodeId);
        VirtualNode activeNode = virtualNodeMapper.selectById(activeNodeId);
        VirtualNode oldNodeAfterParent = virtualNodeMapper.selectById(oldNodeId);

        assertThat(docsNode.getStatus()).isEqualTo(VirtualNodeStatus.RECYCLED);
        assertThat(docsNode.getParentId()).isZero();
        assertThat(docsNode.getOriginalParentId()).isEqualTo(rootId);
        assertThat(docsNode.getLogicalPath()).isEqualTo("/" + TEST_PREFIX + "root/docs");

        for (VirtualNode child : List.of(subNode, keepNode, activeNode)) {
            assertThat(child.getStatus()).isEqualTo(VirtualNodeStatus.RECYCLED);
            assertThat(child.getOriginalParentId()).isEqualTo(child.getParentId());
            assertThat(child.getDeletedAt()).isEqualTo(docsNode.getDeletedAt());
        }
        assertThat(subNode.getParentId()).isEqualTo(docsId);
        assertThat(keepNode.getParentId()).isEqualTo(docsId);
        assertThat(activeNode.getParentId()).isEqualTo(subDirId);

        // 历史已回收文件严格隔离
        assertThat(oldNodeAfterParent.getParentId()).isZero();
        assertThat(oldNodeAfterParent.getOriginalParentId()).isEqualTo(docsId);
        assertThat(oldNodeAfterParent.getDeletedAt()).isEqualTo(oldDeletedAt);
        assertThat(virtualNodeMapper.selectById(siblingId).getStatus()).isEqualTo(VirtualNodeStatus.ACTIVE);

        List<Long> topLevelRecycledIds = jdbcTemplate.queryForList(
            "SELECT id FROM virtual_node WHERE parent_id = 0 AND status = 'RECYCLED' "
                + "AND logical_path LIKE ? ORDER BY id",
            Long.class, "/" + TEST_PREFIX + "%"
        );
        assertThat(topLevelRecycledIds).containsExactlyInAnyOrder(oldNodeId, docsId);

        List<OperationSnapshot> snapshots = snapshotMapper.selectByBatchId(batchId);
        assertThat(snapshots).hasSize(1);
        OperationSnapshot snapshot = snapshots.getFirst();
        assertThat(snapshot.getOpType()).isEqualTo(OperationType.SOFT_DELETE);
        assertThat(snapshot.getStatus()).isEqualTo(SnapshotStatus.COMMITTED);
        assertThat(snapshot.getBeforeState().parentId()).isEqualTo(rootId);
        assertThat(snapshot.getBeforeState().status()).isEqualTo(VirtualNodeStatus.ACTIVE);
        assertThat(snapshot.getAfterState().parentId()).isZero();
        assertThat(snapshot.getAfterState().originalParentId()).isEqualTo(rootId);
        assertThat(snapshot.getAfterState().status()).isEqualTo(VirtualNodeStatus.RECYCLED);
        assertThat(snapshot.getAfterState().deletedAt()).isEqualTo(docsNode.getDeletedAt());

        assertThat(queryRefCount(keepNode.getFileObjectId())).isEqualTo(1);
        assertThat(queryRefCount(activeNode.getFileObjectId())).isEqualTo(1);
        assertThat(Files.exists(oldFile)).isTrue();
        assertThat(Files.exists(keepFile)).isTrue();
        assertThat(Files.exists(activeFile)).isTrue();
    }

    /**
     * 验证混合非法节点整体回滚、父子同选自动收敛及 {@code DEDUP_CLEAN} 快照复用入口
     *
     * @throws Exception MockMvc 执行异常
     */
    @Test
    void shouldConvergeParentChildOverlapSupportDedupCleanAndRollbackAtomicallyOnPartialInvalid() throws Exception {
        long dirId = createDirectory(0L, TEST_PREFIX + "conv-dir");
        long childId = createDirectory(dirId, "child");
        long otherId = createDirectory(0L, TEST_PREFIX + "dedup-dir");

        mockMvc.perform(post(SOFT_DELETE_API)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("nodeIds", List.of(dirId, NON_EXISTENT_NODE_ID)))))
            .andExpect(status().isNotFound());
        assertThat(virtualNodeMapper.selectById(dirId).getStatus()).isEqualTo(VirtualNodeStatus.ACTIVE);
        assertThat(snapshotMapper.selectByTargetNodeId(dirId)).isEmpty();

        String resp = mockMvc.perform(post(SOFT_DELETE_API)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("nodeIds", List.of(childId, dirId, dirId)))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.affectedCount").value(1))
            .andExpect(jsonPath("$.data.cascadedDescendantCount").value(1))
            .andReturn().getResponse().getContentAsString();
        String batchId = objectMapper.readTree(resp).path("data").path("batchId").asText();
        assertThat(snapshotMapper.selectByBatchId(batchId)).hasSize(1);
        assertThat(virtualNodeMapper.selectById(childId).getParentId()).isEqualTo(dirId);

        RecycleSoftDeleteResponse dedupResp = recycleSoftDeleteService.softDeleteNodes(
            List.of(otherId), OperationType.DEDUP_CLEAN
        );
        assertThat(dedupResp.affectedCount()).isEqualTo(1);
        List<OperationSnapshot> dedupSnapshots = snapshotMapper.selectByBatchId(dedupResp.batchId());
        assertThat(dedupSnapshots).hasSize(1);
        assertThat(dedupSnapshots.getFirst().getOpType()).isEqualTo(OperationType.DEDUP_CLEAN);
    }

    /**
     * 验证双线程并发软删除同一目录时无死锁，且仅生成 1 条快照
     *
     * @throws Exception 并发或序列化异常
     */
    @Test
    void shouldSerializeConcurrentSoftDeletesWithoutDeadlock() throws Exception {
        long dirId = createDirectory(0L, TEST_PREFIX + "race-dir");
        long childId = createDirectory(dirId, "child");
        String body = objectMapper.writeValueAsString(Map.of("nodeIds", List.of(dirId)));

        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger statusA = new AtomicInteger();
        AtomicInteger statusB = new AtomicInteger();
        AtomicReference<Throwable> error = new AtomicReference<>();

        Thread threadA = new Thread(() -> runDeleteConcurrently(body, ready, start, statusA, error), "recycle-del-a");
        Thread threadB = new Thread(() -> runDeleteConcurrently(body, ready, start, statusB, error), "recycle-del-b");
        threadA.start();
        threadB.start();

        assertThat(ready.await(CONCURRENCY_TIMEOUT_SECONDS, TimeUnit.SECONDS)).isTrue();
        start.countDown();
        threadA.join(TimeUnit.SECONDS.toMillis(CONCURRENCY_TIMEOUT_SECONDS));
        threadB.join(TimeUnit.SECONDS.toMillis(CONCURRENCY_TIMEOUT_SECONDS));

        assertThat(threadA.isAlive()).isFalse();
        assertThat(threadB.isAlive()).isFalse();
        assertThat(error.get()).isNull();
        assertThat(List.of(statusA.get(), statusB.get())).containsExactlyInAnyOrder(HTTP_OK, HTTP_NOT_FOUND);
        assertThat(virtualNodeMapper.selectById(dirId).getStatus()).isEqualTo(VirtualNodeStatus.RECYCLED);
        assertThat(virtualNodeMapper.selectById(childId).getStatus()).isEqualTo(VirtualNodeStatus.RECYCLED);
        assertThat(snapshotMapper.selectByTargetNodeId(dirId)).hasSize(1);
    }

    private void runDeleteConcurrently(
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
            int code = mockMvc.perform(post(SOFT_DELETE_API)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(body))
                .andReturn().getResponse().getStatus();
            statusHolder.set(code);
        } catch (Throwable ex) {
            errorHolder.compareAndSet(null, ex);
        }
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
        String resp = mockMvc.perform(post(SOURCES_API)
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

    private int queryRefCount(long fileObjectId) {
        Integer count = jdbcTemplate.queryForObject(
            "SELECT ref_count FROM file_object WHERE id = ?", Integer.class, fileObjectId
        );
        return count != null ? count : -1;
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
