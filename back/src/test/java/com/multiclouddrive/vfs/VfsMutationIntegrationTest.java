package com.multiclouddrive.vfs;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.multiclouddrive.snapshot.entity.OperationSnapshot;
import com.multiclouddrive.snapshot.mapper.OperationSnapshotMapper;
import com.multiclouddrive.snapshot.model.OperationType;
import com.multiclouddrive.snapshot.model.SnapshotStatus;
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
 * VFS 重命名、批量移动防成环、后代级联、快照记录与并发防死锁端到端集成测试
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class VfsMutationIntegrationTest {

    /**
     * 集成测试专用命名前缀（不含 SQL 通配符）
     */
    private static final String TEST_PREFIX = "vfs-mut-it-";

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
     * HTTP 200 状态码常量
     */
    private static final int HTTP_OK = 200;

    /**
     * HTTP 400 状态码常量
     */
    private static final int HTTP_BAD_REQUEST = 400;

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
     * 验证含 {@code %}/{@code _} 特殊字符目录重命名级联更新后代、不误伤兄弟目录并写入精确 {@code RENAME} 快照
     *
     * @throws Exception MockMvc 或序列化异常
     */
    @Test
    void shouldRenameWildcardDirectoryCascadeSubtreeAndPersistRenameSnapshot() throws Exception {
        long rootId = createDirectory(0L, TEST_PREFIX + "root");
        long specialId = createDirectory(rootId, "100%_a");
        long subId = createDirectory(specialId, "sub");
        long siblingId = createDirectory(rootId, "100XYa");

        String renameBody = objectMapper.writeValueAsString(Map.of(
            "nodeId", specialId,
            "newName", "100%_renamed"
        ));
        String resp = mockMvc.perform(patch(VFS_API + "/rename")
                .contentType(MediaType.APPLICATION_JSON)
                .content(renameBody))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value(HTTP_OK))
            .andExpect(jsonPath("$.data.affectedCount").value(1))
            .andExpect(jsonPath("$.data.cascadedDescendantCount").value(1))
            .andExpect(jsonPath("$.data.affectedNodes[0].logicalPath")
                .value("/" + TEST_PREFIX + "root/100%_renamed"))
            .andReturn().getResponse().getContentAsString();

        String batchId = objectMapper.readTree(resp).path("data").path("batchId").asText();
        String subPath = queryLogicalPath(subId);
        String siblingPath = queryLogicalPath(siblingId);
        assertThat(subPath).isEqualTo("/" + TEST_PREFIX + "root/100%_renamed/sub");
        assertThat(siblingPath).isEqualTo("/" + TEST_PREFIX + "root/100XYa");

        List<OperationSnapshot> snapshots = snapshotMapper.selectByBatchId(batchId);
        assertThat(snapshots).hasSize(1);
        OperationSnapshot snapshot = snapshots.getFirst();
        assertThat(snapshot.getOpType()).isEqualTo(OperationType.RENAME);
        assertThat(snapshot.getStatus()).isEqualTo(SnapshotStatus.COMMITTED);
        assertThat(snapshot.getBeforeState().name()).isEqualTo("100%_a");
        assertThat(snapshot.getAfterState().name()).isEqualTo("100%_renamed");
        assertThat(snapshot.getAfterState().logicalPath()).isEqualTo("/" + TEST_PREFIX + "root/100%_renamed");
    }

    /**
     * 验证批量移动目录与存量扫描文件、防成环、批内同名冲突整体回滚、响应脱敏与 {@code MOVE} 快照写入
     *
     * @param tempDir JUnit 临时本地目录
     * @throws Exception MockMvc 或文件异常
     */
    @Test
    void shouldMoveBatchSafelyEnforceAntiCycleRollbackOnConflictAndPersistSnapshots(@TempDir Path tempDir) throws Exception {
        Files.writeString(tempDir.resolve("doc.txt"), "hello move", StandardCharsets.UTF_8);
        String sourceName = TEST_PREFIX + "local";
        long sourceId = createLocalSource(sourceName, tempDir);

        long srcA = createDirectory(0L, TEST_PREFIX + "src-a");
        long srcB = createDirectory(0L, TEST_PREFIX + "src-b");
        long destId = createDirectory(0L, TEST_PREFIX + "dest");
        long folderId = createDirectory(srcA, "folder");
        long leafId = createDirectory(folderId, "leaf");
        long dupInA = createDirectory(srcA, "same");
        long dupInB = createDirectory(srcB, "same");

        String scanBody = objectMapper.writeValueAsString(Map.of(
            "targetParentId", srcB,
            "conflictStrategy", "AUTO_RENAME"
        ));
        mockMvc.perform(post(SOURCE_SCAN_API, sourceId)
                .contentType(MediaType.APPLICATION_JSON)
                .content(scanBody))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.importedFiles").value(1));
        long scannedFileId = jdbcTemplate.queryForObject(
            "SELECT id FROM virtual_node WHERE parent_id = ? AND name = 'doc.txt' AND status = 'ACTIVE'",
            Long.class, srcB
        );

        // 防成环：移入自身与移入子孙目录
        mockMvc.perform(patch(VFS_API + "/move")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("nodeIds", List.of(folderId), "targetParentId", folderId))))
            .andExpect(status().isBadRequest());
        mockMvc.perform(patch(VFS_API + "/move")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("nodeIds", List.of(folderId), "targetParentId", leafId))))
            .andExpect(status().isBadRequest());

        // 批内跨目录同名冲突：返回 409 且两个节点与快照表均无脏变更
        mockMvc.perform(patch(VFS_API + "/move")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("nodeIds", List.of(dupInA, dupInB), "targetParentId", destId))))
            .andExpect(status().isConflict());
        assertThat(queryParentId(dupInA)).isEqualTo(srcA);
        assertThat(queryParentId(dupInB)).isEqualTo(srcB);
        assertThat(snapshotMapper.selectByTargetNodeId(dupInA)).isEmpty();
        assertThat(snapshotMapper.selectByTargetNodeId(dupInB)).isEmpty();

        // 合法批量移动：同时移动含子孙目录与已纳管文件
        String moveResp = mockMvc.perform(patch(VFS_API + "/move")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "nodeIds", List.of(folderId, scannedFileId),
                    "targetParentId", destId
                ))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value(HTTP_OK))
            .andExpect(jsonPath("$.data.affectedCount").value(2))
            .andExpect(jsonPath("$.data.cascadedDescendantCount").value(1))
            .andReturn().getResponse().getContentAsString();

        assertThat(moveResp).doesNotContain("encryptedConfig", "objectKey");
        JsonNode dataNode = objectMapper.readTree(moveResp).path("data");
        String batchId = dataNode.path("batchId").asText();
        assertThat(dataNode.path("affectedNodes").get(1).path("storageSourceName").asText()).isEqualTo(sourceName);
        assertThat(dataNode.path("affectedNodes").get(1).path("storageSourceType").asText()).isEqualTo("LOCAL");

        assertThat(queryLogicalPath(folderId)).isEqualTo("/" + TEST_PREFIX + "dest/folder");
        assertThat(queryLogicalPath(leafId)).isEqualTo("/" + TEST_PREFIX + "dest/folder/leaf");
        assertThat(queryLogicalPath(scannedFileId)).isEqualTo("/" + TEST_PREFIX + "dest/doc.txt");

        List<OperationSnapshot> snapshots = snapshotMapper.selectByBatchId(batchId);
        assertThat(snapshots).hasSize(2);
        assertThat(snapshots).allMatch(item -> item.getOpType() == OperationType.MOVE);
        assertThat(snapshots).allMatch(item -> item.getStatus() == SnapshotStatus.COMMITTED);
        assertThat(snapshots.get(0).getBeforeState().parentId()).isEqualTo(srcA);
        assertThat(snapshots.get(0).getAfterState().parentId()).isEqualTo(destId);
        assertThat(snapshots.get(1).getBeforeState().parentId()).isEqualTo(srcB);
        assertThat(snapshots.get(1).getAfterState().parentId()).isEqualTo(destId);
    }

    /**
     * 验证双向并发对移（{@code A -> B} 与 {@code B -> A}）在统一 ID 升序排他锁下无死锁且不形成环路
     *
     * @throws Exception 线程或断言异常
     */
    @Test
    void shouldSerializeOpposingConcurrentMovesWithoutDeadlockOrCycle() throws Exception {
        long dirA = createDirectory(0L, TEST_PREFIX + "swap-a");
        long dirB = createDirectory(0L, TEST_PREFIX + "swap-b");
        String moveAToB = objectMapper.writeValueAsString(Map.of("nodeIds", List.of(dirA), "targetParentId", dirB));
        String moveBToA = objectMapper.writeValueAsString(Map.of("nodeIds", List.of(dirB), "targetParentId", dirA));

        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger statusA = new AtomicInteger();
        AtomicInteger statusB = new AtomicInteger();
        AtomicReference<Throwable> error = new AtomicReference<>();

        Thread threadA = new Thread(() -> runMoveConcurrently(moveAToB, ready, start, statusA, error), "vfs-move-a");
        Thread threadB = new Thread(() -> runMoveConcurrently(moveBToA, ready, start, statusB, error), "vfs-move-b");
        threadA.start();
        threadB.start();

        assertThat(ready.await(CONCURRENCY_TIMEOUT_SECONDS, TimeUnit.SECONDS)).isTrue();
        start.countDown();
        threadA.join(TimeUnit.SECONDS.toMillis(CONCURRENCY_TIMEOUT_SECONDS));
        threadB.join(TimeUnit.SECONDS.toMillis(CONCURRENCY_TIMEOUT_SECONDS));

        assertThat(threadA.isAlive()).isFalse();
        assertThat(threadB.isAlive()).isFalse();
        assertThat(error.get()).isNull();
        assertThat(List.of(statusA.get(), statusB.get()))
            .containsExactlyInAnyOrder(HTTP_OK, HTTP_BAD_REQUEST);

        long parentA = queryParentId(dirA);
        long parentB = queryParentId(dirB);
        boolean acyclic = (parentA == dirB && parentB == 0L) || (parentB == dirA && parentA == 0L);
        assertThat(acyclic).isTrue();
    }

    private void runMoveConcurrently(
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
            int code = mockMvc.perform(patch(VFS_API + "/move")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(body))
                .andReturn().getResponse().getStatus();
            statusHolder.set(code);
        } catch (Throwable ex) {
            errorHolder.compareAndSet(null, ex);
        }
    }

    private long createDirectory(long parentId, String name) throws Exception {
        String body = objectMapper.writeValueAsString(Map.of("parentId", parentId, "name", name));
        String resp = mockMvc.perform(post(VFS_API + "/mkdir")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
            .andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString();
        return objectMapper.readTree(resp).path("data").path("id").asLong();
    }

    private long createLocalSource(String name, Path dir) throws Exception {
        String body = objectMapper.writeValueAsString(Map.of(
            "name", name,
            "sourceType", "LOCAL",
            "basePath", dir.toString(),
            "priorityWeight", 50
        ));
        String resp = mockMvc.perform(post(SOURCES_API)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
            .andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString();
        return objectMapper.readTree(resp).path("data").path("id").asLong();
    }

    private String queryLogicalPath(long nodeId) {
        return jdbcTemplate.queryForObject("SELECT logical_path FROM virtual_node WHERE id = ?", String.class, nodeId);
    }

    private long queryParentId(long nodeId) {
        Long parentId = jdbcTemplate.queryForObject("SELECT parent_id FROM virtual_node WHERE id = ?", Long.class, nodeId);
        return parentId != null ? parentId : -1L;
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
