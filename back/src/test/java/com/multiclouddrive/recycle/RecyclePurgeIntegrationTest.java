package com.multiclouddrive.recycle;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.multiclouddrive.source.mapper.StorageSourceMapper;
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
import org.springframework.test.web.servlet.MockMvc;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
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
        assertThat(virtualNodeMapper.selectRecycledSubtreeFileObjectIds(List.of(dirId))).containsExactly(fileObjectId);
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
