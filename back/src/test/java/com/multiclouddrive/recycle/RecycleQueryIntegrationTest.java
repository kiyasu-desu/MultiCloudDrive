package com.multiclouddrive.recycle;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.multiclouddrive.recycle.model.RecycledNodeProjection;
import com.multiclouddrive.storage.model.StorageType;
import com.multiclouddrive.vfs.entity.VirtualNode;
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
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 虚拟回收站顶层列表聚合、目录后代统计与筛选排序 PostgreSQL 集成测试
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class RecycleQueryIntegrationTest {

    /**
     * 集成测试专用命名前缀（不含 SQL 通配符）
     */
    private static final String TEST_PREFIX = "recycle-qry-it-";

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
     * 验证递归 CTE 仅返回顶层 {@code RECYCLED} 节点，精确聚合目录统计并判定原父目录可用状态
     *
     * @param tempDir JUnit 临时本地目录
     * @throws Exception MockMvc 或文件 IO 异常
     */
    @Test
    void shouldQueryTopLevelRecycledWithSubtreeStatsAndOriginalParentStatus(@TempDir Path tempDir) throws Exception {
        Files.writeString(tempDir.resolve("old.txt"), "0123456789", StandardCharsets.UTF_8);
        Files.writeString(tempDir.resolve("keep.txt"), "a".repeat(25), StandardCharsets.UTF_8);
        Path subDirPath = Files.createDirectories(tempDir.resolve("sub"));
        Files.writeString(subDirPath.resolve("active.txt"), "b".repeat(40), StandardCharsets.UTF_8);

        long sourceId = createLocalSource(TEST_PREFIX + "local", tempDir);
        long workId = createDirectory(0L, TEST_PREFIX + "work");
        long docsId = createDirectory(workId, "docs");
        long emptyDirId = createDirectory(workId, "empty-dir");
        long rootDirId = createDirectory(0L, TEST_PREFIX + "root-dir");

        mockMvc.perform(post(SOURCE_SCAN_API, sourceId)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("targetParentId", docsId))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.importedFiles").value(3));

        long oldNodeId = findActiveNodeId(docsId, "old.txt");
        softDelete(oldNodeId);
        softDelete(docsId);
        softDelete(emptyDirId);
        softDelete(rootDirId);
        insertPurgedDir(TEST_PREFIX + "purged-dir");

        Map<Long, RecycledNodeProjection> byId = virtualNodeMapper.selectTopLevelRecycledWithStats().stream()
            .filter(item -> item.getLogicalPath() != null && item.getLogicalPath().startsWith("/" + TEST_PREFIX))
            .collect(Collectors.toMap(RecycledNodeProjection::getId, Function.identity()));

        assertThat(byId.keySet()).containsExactlyInAnyOrder(oldNodeId, docsId, emptyDirId, rootDirId);

        RecycledNodeProjection docs = byId.get(docsId);
        assertThat(docs.getNodeType()).isEqualTo(VirtualNodeType.DIR);
        assertThat(docs.getChildCount()).isEqualTo(3);
        assertThat(docs.getFileCount()).isEqualTo(2);
        assertThat(docs.getTotalSize()).isEqualTo(65L);
        assertThat(docs.getOriginalParentId()).isEqualTo(workId);
        assertThat(docs.getOriginalParentAvailable()).isTrue();
        assertThat(docs.getFileSize()).isNull();
        assertThat(docs.getStorageSourceId()).isNull();

        RecycledNodeProjection oldFile = byId.get(oldNodeId);
        assertThat(oldFile.getNodeType()).isEqualTo(VirtualNodeType.FILE);
        assertThat(oldFile.getChildCount()).isZero();
        assertThat(oldFile.getFileCount()).isEqualTo(1);
        assertThat(oldFile.getTotalSize()).isEqualTo(10L);
        assertThat(oldFile.getFileSize()).isEqualTo(10L);
        assertThat(oldFile.getOriginalParentId()).isEqualTo(docsId);
        assertThat(oldFile.getOriginalParentAvailable()).isFalse();
        assertThat(oldFile.getStorageSourceName()).isEqualTo(TEST_PREFIX + "local");
        assertThat(oldFile.getStorageSourceType()).isEqualTo(StorageType.LOCAL);
        assertThat(oldFile.getStorageHealthStatus()).isNotNull();

        RecycledNodeProjection emptyDir = byId.get(emptyDirId);
        assertThat(emptyDir.getChildCount()).isZero();
        assertThat(emptyDir.getFileCount()).isZero();
        assertThat(emptyDir.getTotalSize()).isZero();
        assertThat(emptyDir.getOriginalParentAvailable()).isTrue();

        RecycledNodeProjection rootDir = byId.get(rootDirId);
        assertThat(rootDir.getOriginalParentId()).isZero();
        assertThat(rootDir.getOriginalParentAvailable()).isTrue();
    }

    /**
     * 验证空回收站下 REST 查询接口返回全零汇总与空列表
     *
     * @throws Exception MockMvc 执行异常
     */
    @Test
    void shouldReturnEmptyRecycleListWhenNoRecycledNodesExist() throws Exception {
        mockMvc.perform(get("/api/v1/recycle"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value(200))
            .andExpect(jsonPath("$.data.totalCount").value(0))
            .andExpect(jsonPath("$.data.dirCount").value(0))
            .andExpect(jsonPath("$.data.fileCount").value(0))
            .andExpect(jsonPath("$.data.totalBytes").value(0))
            .andExpect(jsonPath("$.data.filteredCount").value(0))
            .andExpect(jsonPath("$.data.items").isArray())
            .andExpect(jsonPath("$.data.items").isEmpty());
    }

    /**
     * 验证端到端 HTTP 浏览、筛选、排序、参数校验与响应脱敏
     *
     * @param tempDir JUnit 临时本地目录
     * @throws Exception MockMvc 或文件 IO 异常
     */
    @Test
    void shouldListFilterAndSortRecycledItemsViaHttpWithoutSensitiveFields(@TempDir Path tempDir) throws Exception {
        Files.writeString(tempDir.resolve("alpha.txt"), "12345", StandardCharsets.UTF_8);
        Files.writeString(tempDir.resolve("old.txt"), "1234567890", StandardCharsets.UTF_8);
        Path subPath = Files.createDirectories(tempDir.resolve("sub"));
        Files.writeString(subPath.resolve("big.bin"), "x".repeat(100), StandardCharsets.UTF_8);

        long sourceId = createLocalSource(TEST_PREFIX + "http-src", tempDir);
        long rootId = createDirectory(0L, TEST_PREFIX + "http-root");
        long docsId = createDirectory(rootId, "docs");
        mockMvc.perform(post(SOURCE_SCAN_API, sourceId)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("targetParentId", docsId))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.importedFiles").value(3));

        softDelete(findActiveNodeId(docsId, "old.txt"));
        softDelete(docsId);

        String fullResp = mockMvc.perform(get("/api/v1/recycle"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.totalCount").value(2))
            .andExpect(jsonPath("$.data.dirCount").value(1))
            .andExpect(jsonPath("$.data.fileCount").value(1))
            .andExpect(jsonPath("$.data.totalBytes").value(115))
            .andExpect(jsonPath("$.data.filteredCount").value(2))
            .andExpect(jsonPath("$.data.items[0].name").value("docs"))
            .andExpect(jsonPath("$.data.items[1].name").value("old.txt"))
            .andReturn().getResponse().getContentAsString();
        assertThat(fullResp).doesNotContain("encryptedConfig", "objectKey");

        mockMvc.perform(get("/api/v1/recycle").param("keyword", "OLD").param("nodeType", "FILE"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.totalCount").value(2))
            .andExpect(jsonPath("$.data.totalBytes").value(115))
            .andExpect(jsonPath("$.data.filteredCount").value(1))
            .andExpect(jsonPath("$.data.items[0].name").value("old.txt"))
            .andExpect(jsonPath("$.data.items[0].originalParentAvailable").value(false));

        mockMvc.perform(get("/api/v1/recycle").param("sortBy", "size").param("sortOrder", "asc"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.items[0].name").value("old.txt"))
            .andExpect(jsonPath("$.data.items[1].name").value("docs"));

        mockMvc.perform(get("/api/v1/recycle").param("sortBy", "name").param("sortOrder", "desc"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.items[0].name").value("old.txt"))
            .andExpect(jsonPath("$.data.items[1].name").value("docs"));

        mockMvc.perform(get("/api/v1/recycle").param("sortBy", "invalid"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value(400));
    }

    private void softDelete(long nodeId) throws Exception {
        mockMvc.perform(post(SOFT_DELETE_API)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("nodeIds", List.of(nodeId)))))
            .andExpect(status().isOk());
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

    private void insertPurgedDir(String name) {
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        VirtualNode node = new VirtualNode();
        node.setParentId(0L);
        node.setNodeType(VirtualNodeType.DIR);
        node.setName(name);
        node.setLogicalPath("/" + name);
        node.setStatus(VirtualNodeStatus.PURGED);
        node.setOriginalParentId(0L);
        node.setDeletedAt(now);
        node.setCreatedAt(now);
        node.setUpdatedAt(now);
        virtualNodeMapper.insert(node);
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
