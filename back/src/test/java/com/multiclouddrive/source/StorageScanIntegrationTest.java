package com.multiclouddrive.source;

import com.fasterxml.jackson.databind.ObjectMapper;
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
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 存量物理文件幂等扫描纳管端到端集成测试
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class StorageScanIntegrationTest {

    /**
     * 测试存储源与逻辑路径前缀（不含 SQL 通配符）
     */
    private static final String TEST_NAME_PREFIX = "scan-it-";

    /**
     * 存储源集合接口路径
     */
    private static final String SOURCES_API = "/api/v1/sources";

    /**
     * 存储源存量扫描接口路径模板
     */
    private static final String SOURCE_SCAN_API = "/api/v1/sources/{id}/scan";

    /**
     * 存储源启停状态接口路径模板
     */
    private static final String SOURCE_STATUS_API = "/api/v1/sources/{id}/status";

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
     * PostgreSQL 数据验证与清理工具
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
     * 用例执行后按外键顺序清理虚拟节点、物理对象与存储源
     */
    @AfterEach
    void tearDown() {
        cleanUpTestData();
    }

    /**
     * 验证嵌套目录首次全量扫描、MIME 补全、懒哈希置空以及二次扫描幂等跳过回收站文件
     *
     * @param tempDir JUnit 临时本地目录
     * @throws Exception MockMvc 或文件操作异常
     */
    @Test
    void shouldScanLocalNestedDirectoryIdempotentlyAndRespectRecycledFiles(@TempDir Path tempDir) throws Exception {
        Path docsDir = tempDir.resolve("scan-it-docs/2026");
        Files.createDirectories(docsDir);
        Files.writeString(docsDir.resolve("readme.md"), "# hello scan", StandardCharsets.UTF_8);
        Files.writeString(tempDir.resolve("scan-it-notes.txt"), "notes body", StandardCharsets.UTF_8);

        long sourceId = createLocalSource(TEST_NAME_PREFIX + "local-main", tempDir);

        mockMvc.perform(post(SOURCE_SCAN_API, sourceId))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value(200))
            .andExpect(jsonPath("$.data.scannedTotal").value(2))
            .andExpect(jsonPath("$.data.importedFiles").value(2))
            .andExpect(jsonPath("$.data.createdDirectories").value(2))
            .andExpect(jsonPath("$.data.skippedExisting").value(0))
            .andExpect(jsonPath("$.data.failedCount").value(0));

        Map<String, Object> readmeRow = jdbcTemplate.queryForMap(
            "SELECT quick_hash, sha256, mime_type, ref_count FROM file_object "
                + "WHERE storage_source_id = ? AND object_key = 'scan-it-docs/2026/readme.md'",
            sourceId
        );
        assertThat(readmeRow.get("quick_hash")).isNull();
        assertThat(readmeRow.get("sha256")).isNull();
        assertThat(readmeRow.get("mime_type")).isEqualTo("text/markdown");
        assertThat(readmeRow.get("ref_count")).isEqualTo(1);

        Integer recycledUpdated = jdbcTemplate.update(
            "UPDATE virtual_node SET status = 'RECYCLED' WHERE logical_path = '/scan-it-notes.txt'"
        );
        assertThat(recycledUpdated).isEqualTo(1);

        Files.writeString(docsDir.resolve("extra.pdf"), "pdf-placeholder", StandardCharsets.UTF_8);

        mockMvc.perform(post(SOURCE_SCAN_API, sourceId))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.scannedTotal").value(3))
            .andExpect(jsonPath("$.data.importedFiles").value(1))
            .andExpect(jsonPath("$.data.createdDirectories").value(0))
            .andExpect(jsonPath("$.data.skippedExisting").value(2));

        String notesStatus = jdbcTemplate.queryForObject(
            "SELECT status FROM virtual_node WHERE logical_path = '/scan-it-notes.txt'",
            String.class
        );
        assertThat(notesStatus).isEqualTo("RECYCLED");
    }

    /**
     * 验证前缀筛选、目标挂载父目录、SKIP/AUTO_RENAME 冲突策略以及停用/不存在源拦截
     *
     * @param tempDir JUnit 临时根目录
     * @throws Exception MockMvc 或文件操作异常
     */
    @Test
    void shouldHandleConflictStrategiesTargetParentPrefixAndDisabledGuard(@TempDir Path tempDir) throws Exception {
        Path firstRoot = tempDir.resolve("first");
        Path secondRoot = tempDir.resolve("second");
        Files.createDirectories(firstRoot.resolve("sub"));
        Files.createDirectories(secondRoot.resolve("sub"));
        Files.writeString(firstRoot.resolve("sub/report.pdf"), "v1-content", StandardCharsets.UTF_8);
        Files.writeString(firstRoot.resolve("ignored.txt"), "outside-prefix", StandardCharsets.UTF_8);
        Files.writeString(secondRoot.resolve("sub/report.pdf"), "v2-content", StandardCharsets.UTF_8);

        jdbcTemplate.update(
            "INSERT INTO virtual_node (parent_id, node_type, name, logical_path, status) "
                + "VALUES (0, 'DIR', 'scan-it-mount', '/scan-it-mount', 'ACTIVE')"
        );
        Long mountDirId = jdbcTemplate.queryForObject(
            "SELECT id FROM virtual_node WHERE logical_path = '/scan-it-mount' AND status = 'ACTIVE'",
            Long.class
        );

        long firstSourceId = createLocalSource(TEST_NAME_PREFIX + "first", firstRoot);
        long secondSourceId = createLocalSource(TEST_NAME_PREFIX + "second", secondRoot);

        String firstBody = objectMapper.writeValueAsString(Map.of(
            "prefix", "sub",
            "targetParentId", mountDirId
        ));
        mockMvc.perform(post(SOURCE_SCAN_API, firstSourceId)
                .contentType(MediaType.APPLICATION_JSON)
                .content(firstBody))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.scannedTotal").value(1))
            .andExpect(jsonPath("$.data.importedFiles").value(1))
            .andExpect(jsonPath("$.data.createdDirectories").value(1));

        String skipBody = objectMapper.writeValueAsString(Map.of(
            "prefix", "sub",
            "targetParentId", mountDirId,
            "conflictStrategy", "SKIP"
        ));
        mockMvc.perform(post(SOURCE_SCAN_API, secondSourceId)
                .contentType(MediaType.APPLICATION_JSON)
                .content(skipBody))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.importedFiles").value(0))
            .andExpect(jsonPath("$.data.skippedConflict").value(1))
            .andExpect(jsonPath("$.data.warnings[0]").exists());

        String renameBody = objectMapper.writeValueAsString(Map.of(
            "prefix", "sub",
            "targetParentId", mountDirId,
            "conflictStrategy", "AUTO_RENAME"
        ));
        mockMvc.perform(post(SOURCE_SCAN_API, secondSourceId)
                .contentType(MediaType.APPLICATION_JSON)
                .content(renameBody))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.importedFiles").value(1))
            .andExpect(jsonPath("$.data.skippedConflict").value(0));

        Integer renamedExists = jdbcTemplate.queryForObject(
            "SELECT COUNT(1) FROM virtual_node WHERE logical_path = '/scan-it-mount/sub/report (1).pdf' AND status = 'ACTIVE'",
            Integer.class
        );
        assertThat(renamedExists).isEqualTo(1);

        mockMvc.perform(patch(SOURCE_STATUS_API, secondSourceId)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"enabled\":false}"))
            .andExpect(status().isOk());

        mockMvc.perform(post(SOURCE_SCAN_API, secondSourceId))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value(409));

        mockMvc.perform(post(SOURCE_SCAN_API, 999999L))
            .andExpect(status().isNotFound())
            .andExpect(jsonPath("$.code").value(404));
    }

    /**
     * 验证真实 PostgreSQL 下单条文件因超长逻辑路径回滚时不残留孤儿空目录，且后续条目继续成功
     *
     * @param tempDir JUnit 临时本地目录
     * @throws Exception MockMvc 或文件操作异常
     */
    @Test
    void shouldRollbackSingleEntryWithoutLeavingOrphanDirAndContinueBatch(@TempDir Path tempDir) throws Exception {
        long parentId = 0L;
        String currentPath = "";
        for (int i = 0; i < 10; i++) {
            String seg = (i == 0 ? "scan-it-deep-" : "d" + i + "-") + "x".repeat(i == 0 ? 189 : 199);
            currentPath = currentPath + "/" + seg;
            jdbcTemplate.update(
                "INSERT INTO virtual_node (parent_id, node_type, name, logical_path, status) "
                    + "VALUES (?, 'DIR', ?, ?, 'ACTIVE')",
                parentId, seg, currentPath
            );
            parentId = jdbcTemplate.queryForObject(
                "SELECT id FROM virtual_node WHERE logical_path = ? AND status = 'ACTIVE'",
                Long.class, currentPath
            );
        }
        // currentPath 长度 2030：ok.txt 总长 2037 <= 2048；orphan-dir/exceeds-limit-filename.txt 总长 2068 > 2048
        assertThat(currentPath.length()).isEqualTo(2030);

        Path orphanDir = tempDir.resolve("orphan-dir");
        Files.createDirectories(orphanDir);
        Files.writeString(orphanDir.resolve("exceeds-limit-filename.txt"), "too-deep", StandardCharsets.UTF_8);
        Files.writeString(tempDir.resolve("ok.txt"), "valid", StandardCharsets.UTF_8);

        long sourceId = createLocalSource(TEST_NAME_PREFIX + "rollback-it", tempDir);
        String body = objectMapper.writeValueAsString(Map.of("targetParentId", parentId));

        mockMvc.perform(post(SOURCE_SCAN_API, sourceId)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value(200))
            .andExpect(jsonPath("$.data.scannedTotal").value(2))
            .andExpect(jsonPath("$.data.importedFiles").value(1))
            .andExpect(jsonPath("$.data.createdDirectories").value(0))
            .andExpect(jsonPath("$.data.failedCount").value(1));

        Integer orphanCount = jdbcTemplate.queryForObject(
            "SELECT COUNT(1) FROM virtual_node WHERE parent_id = ? AND name = 'orphan-dir'",
            Integer.class, parentId
        );
        Integer okCount = jdbcTemplate.queryForObject(
            "SELECT COUNT(1) FROM virtual_node WHERE parent_id = ? AND name = 'ok.txt' AND status = 'ACTIVE'",
            Integer.class, parentId
        );
        assertThat(orphanCount).isZero();
        assertThat(okCount).isEqualTo(1);
    }

    /**
     * 验证 prefix 扫描按目录边界隔离兄弟目录与兄弟文件
     *
     * @param tempDir JUnit 临时本地目录
     * @throws Exception MockMvc 或文件操作异常
     */
    @Test
    void shouldIsolateSiblingDirectoriesAndFilesByPrefix(@TempDir Path tempDir) throws Exception {
        Files.createDirectories(tempDir.resolve("sub-2025"));
        Files.writeString(tempDir.resolve("sub-2025/ignore.txt"), "sibling-dir", StandardCharsets.UTF_8);
        Files.writeString(tempDir.resolve("sub.txt"), "sibling-file", StandardCharsets.UTF_8);

        long sourceId = createLocalSource(TEST_NAME_PREFIX + "prefix-boundary", tempDir);
        String body = objectMapper.writeValueAsString(Map.of("prefix", "sub"));

        mockMvc.perform(post(SOURCE_SCAN_API, sourceId)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.scannedTotal").value(0))
            .andExpect(jsonPath("$.data.importedFiles").value(0));

        Files.createDirectories(tempDir.resolve("sub"));
        Files.writeString(tempDir.resolve("sub/keep.txt"), "inside-prefix", StandardCharsets.UTF_8);

        mockMvc.perform(post(SOURCE_SCAN_API, sourceId)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.scannedTotal").value(1))
            .andExpect(jsonPath("$.data.importedFiles").value(1));

        Integer keptCount = jdbcTemplate.queryForObject(
            "SELECT COUNT(1) FROM file_object WHERE storage_source_id = ? AND object_key = 'sub/keep.txt'",
            Integer.class, sourceId
        );
        Integer totalManaged = jdbcTemplate.queryForObject(
            "SELECT COUNT(1) FROM file_object WHERE storage_source_id = ?",
            Integer.class, sourceId
        );
        assertThat(keptCount).isEqualTo(1);
        assertThat(totalManaged).isEqualTo(1);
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
            .andReturn()
            .getResponse()
            .getContentAsString();
        return objectMapper.readTree(resp).path("data").path("id").asLong();
    }

    private void cleanUpTestData() {
        jdbcTemplate.update(
            "DELETE FROM virtual_node WHERE file_object_id IN ("
                + "SELECT id FROM file_object WHERE storage_source_id IN ("
                + "SELECT id FROM storage_source WHERE name LIKE ?))",
            TEST_NAME_PREFIX + "%"
        );
        jdbcTemplate.update("DELETE FROM virtual_node WHERE logical_path LIKE ?", "/" + TEST_NAME_PREFIX + "%");
        jdbcTemplate.update(
            "DELETE FROM file_object WHERE storage_source_id IN (SELECT id FROM storage_source WHERE name LIKE ?)",
            TEST_NAME_PREFIX + "%"
        );
        jdbcTemplate.update("DELETE FROM storage_source WHERE name LIKE ?", TEST_NAME_PREFIX + "%");
    }
}
