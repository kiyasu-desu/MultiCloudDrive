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
     * VFS 接口基础路径
     */
    private static final String VFS_API = "/api/v1/vfs";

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
