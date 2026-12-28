package com.multiclouddrive.vfs;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.multiclouddrive.common.api.ErrorCode;
import com.multiclouddrive.common.exception.BusinessException;
import com.multiclouddrive.vfs.dto.VfsMkdirRequest;
import com.multiclouddrive.vfs.service.VfsTreeService;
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
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * VFS 虚拟目录浏览、面包屑导航、建目录与存量扫描联动端到端集成测试
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class VfsTreeIntegrationTest {

    /**
     * 集成测试专用命名前缀（不含 SQL 通配符）
     */
    private static final String TEST_PREFIX = "vfs-tree-it-";

    /**
     * 存储源集合接口路径
     */
    private static final String SOURCES_API = "/api/v1/sources";

    /**
     * 存储源存量扫描接口路径模板
     */
    private static final String SOURCE_SCAN_API = "/api/v1/sources/{id}/scan";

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
     * PostgreSQL 数据验证与清理工具
     */
    @Autowired
    private JdbcTemplate jdbcTemplate;

    /**
     * VFS 目录树服务
     */
    @Autowired
    private VfsTreeService vfsTreeService;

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
     * 验证多级建目录、递归 CTE 面包屑、目录树查询、重名冲突、回收站隔离与断裂祖先链拦截
     *
     * @throws Exception MockMvc 或序列化异常
     */
    @Test
    void shouldManageNestedDirectoriesBreadcrumbsConflictsAndBrokenAncestorChains() throws Exception {
        long rootDirId = createDirectory(0L, TEST_PREFIX + "root");
        long yearDirId = createDirectory(rootDirId, "2026");
        long docsDirId = createDirectory(yearDirId, "docs");

        String duplicateBody = objectMapper.writeValueAsString(Map.of("parentId", yearDirId, "name", "docs"));
        mockMvc.perform(post(VFS_API + "/mkdir")
                .contentType(MediaType.APPLICATION_JSON)
                .content(duplicateBody))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value(409));

        mockMvc.perform(get(VFS_API + "/children").param("parentId", String.valueOf(yearDirId)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.currentPath").value("/" + TEST_PREFIX + "root/2026"))
            .andExpect(jsonPath("$.data.breadcrumbs.length()").value(3))
            .andExpect(jsonPath("$.data.breadcrumbs[0].id").value(0))
            .andExpect(jsonPath("$.data.breadcrumbs[0].name").value("根目录"))
            .andExpect(jsonPath("$.data.breadcrumbs[1].id").value(rootDirId))
            .andExpect(jsonPath("$.data.breadcrumbs[2].id").value(yearDirId))
            .andExpect(jsonPath("$.data.items.length()").value(1))
            .andExpect(jsonPath("$.data.items[0].id").value(docsDirId))
            .andExpect(jsonPath("$.data.items[0].name").value("docs"));

        String dirsJson = mockMvc.perform(get(VFS_API + "/directories"))
            .andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString();
        JsonNode dirsNode = objectMapper.readTree(dirsJson).path("data");
        assertThat(dirsNode.findValuesAsText("logicalPath")).contains(
            "/" + TEST_PREFIX + "root",
            "/" + TEST_PREFIX + "root/2026",
            "/" + TEST_PREFIX + "root/2026/docs"
        );

        mockMvc.perform(get(VFS_API + "/nodes/{nodeId}", docsDirId))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.id").value(docsDirId))
            .andExpect(jsonPath("$.data.nodeType").value("DIR"))
            .andExpect(jsonPath("$.data.logicalPath").value("/" + TEST_PREFIX + "root/2026/docs"));

        jdbcTemplate.update("UPDATE virtual_node SET status = 'RECYCLED' WHERE id = ?", docsDirId);
        mockMvc.perform(get(VFS_API + "/children").param("parentId", String.valueOf(docsDirId)))
            .andExpect(status().isNotFound());
        mockMvc.perform(get(VFS_API + "/nodes/{nodeId}", docsDirId))
            .andExpect(status().isNotFound());
        mockMvc.perform(get(VFS_API + "/children").param("parentId", String.valueOf(yearDirId)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.items.length()").value(0));

        long recreatedDocsId = createDirectory(yearDirId, "docs");
        assertThat(recreatedDocsId).isNotEqualTo(docsDirId);

        // 模拟顶层父目录进入回收站但子目录仍为 ACTIVE，验证全部 VFS 接口的祖先链隔离口径一致
        jdbcTemplate.update("UPDATE virtual_node SET status = 'RECYCLED' WHERE id = ?", rootDirId);
        mockMvc.perform(get(VFS_API + "/children").param("parentId", String.valueOf(yearDirId)))
            .andExpect(status().isNotFound());
        String afterRecycleDirsJson = mockMvc.perform(get(VFS_API + "/directories"))
            .andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString();
        JsonNode afterRecycleDirs = objectMapper.readTree(afterRecycleDirsJson).path("data");
        assertThat(afterRecycleDirs.findValuesAsText("logicalPath")).doesNotContain(
            "/" + TEST_PREFIX + "root",
            "/" + TEST_PREFIX + "root/2026",
            "/" + TEST_PREFIX + "root/2026/docs"
        );
        mockMvc.perform(get(VFS_API + "/nodes/{nodeId}", yearDirId))
            .andExpect(status().isNotFound());
        mockMvc.perform(get(VFS_API + "/nodes/{nodeId}", recreatedDocsId))
            .andExpect(status().isNotFound());
        String mkdirUnderRecycledBody = objectMapper.writeValueAsString(Map.of("parentId", yearDirId, "name", "sub"));
        mockMvc.perform(post(VFS_API + "/mkdir")
                .contentType(MediaType.APPLICATION_JSON)
                .content(mkdirUnderRecycledBody))
            .andExpect(status().isNotFound());
    }

    /**
     * 验证超过 256 层深度的合法嵌套目录仍可正常浏览面包屑与查询节点详情
     *
     * @throws Exception MockMvc 或序列化异常
     */
    @Test
    void shouldBrowseAndInspectDirectoriesDeeperThan256Levels() throws Exception {
        long currentId = vfsTreeService.createDirectory(new VfsMkdirRequest(0L, TEST_PREFIX + "deep")).id();
        for (int level = 1; level < 260; level++) {
            currentId = vfsTreeService.createDirectory(new VfsMkdirRequest(currentId, "a")).id();
        }

        mockMvc.perform(get(VFS_API + "/children").param("parentId", String.valueOf(currentId)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.breadcrumbs.length()").value(261));
        mockMvc.perform(get(VFS_API + "/nodes/{nodeId}", currentId))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.id").value(currentId));
    }

    /**
     * 验证双线程并发建同名目录命中 PostgreSQL 唯一索引 {@code 23505} 并正确映射为 {@code 409 Conflict}
     *
     * @throws Exception 线程调度或并发异常
     */
    @Test
    void shouldHandleConcurrentMkdirUniqueViolationAsConflict() throws Exception {
        long parentId = vfsTreeService.createDirectory(new VfsMkdirRequest(0L, TEST_PREFIX + "race")).id();
        AtomicInteger threadIndex = new AtomicInteger(1);
        ThreadPoolExecutor executor = new ThreadPoolExecutor(
            2,
            2,
            0L,
            TimeUnit.MILLISECONDS,
            new LinkedBlockingQueue<>(),
            runnable -> new Thread(runnable, "vfs-mkdir-race-" + threadIndex.getAndIncrement())
        );
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<Integer>> futures = List.of(
                executor.submit(() -> runConcurrentMkdir(parentId, "same", ready, start)),
                executor.submit(() -> runConcurrentMkdir(parentId, "same", ready, start))
            );
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            List<Integer> outcomes = List.of(
                futures.get(0).get(10, TimeUnit.SECONDS),
                futures.get(1).get(10, TimeUnit.SECONDS)
            );
            assertThat(outcomes).containsExactlyInAnyOrder(200, 409);
        } finally {
            executor.shutdownNow();
            executor.awaitTermination(5, TimeUnit.SECONDS);
        }

        Integer activeCount = jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM virtual_node WHERE parent_id = ? AND name = ? AND status = 'ACTIVE'",
            Integer.class,
            parentId,
            "same"
        );
        assertThat(activeCount).isEqualTo(1);
    }

    private int runConcurrentMkdir(long parentId, String name, CountDownLatch ready, CountDownLatch start)
        throws InterruptedException {
        ready.countDown();
        start.await(5, TimeUnit.SECONDS);
        try {
            vfsTreeService.createDirectory(new VfsMkdirRequest(parentId, name));
            return 200;
        } catch (BusinessException ex) {
            if (ex.getErrorCode() == ErrorCode.CONFLICT) {
                return 409;
            }
            throw ex;
        }
    }

    /**
     * 验证存量扫描挂载至指定 VFS 目录后的联表浏览、过滤排序、响应脱敏及文件节点禁止浏览子节点
     *
     * @param tempDir JUnit 临时本地存储目录
     * @throws Exception MockMvc 或文件操作异常
     */
    @Test
    void shouldBrowseScannedFilesWithMetadataSortingFilteringAndRedaction(@TempDir Path tempDir) throws Exception {
        Files.writeString(tempDir.resolve("notes.md"), "small note", StandardCharsets.UTF_8);
        Files.write(tempDir.resolve("big.bin"), new byte[4096]);
        Files.createDirectories(tempDir.resolve("sub"));
        Files.writeString(tempDir.resolve("sub/guide.txt"), "nested guide", StandardCharsets.UTF_8);

        String sourceName = TEST_PREFIX + "local";
        long sourceId = createLocalSource(sourceName, tempDir);
        long mountedDirId = createDirectory(0L, TEST_PREFIX + "mounted");

        String scanBody = objectMapper.writeValueAsString(Map.of(
            "targetParentId", mountedDirId,
            "conflictStrategy", "AUTO_RENAME"
        ));
        mockMvc.perform(post(SOURCE_SCAN_API, sourceId)
                .contentType(MediaType.APPLICATION_JSON)
                .content(scanBody))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.importedFiles").value(3));

        String rawListResp = mockMvc.perform(get(VFS_API + "/children")
                .param("parentId", String.valueOf(mountedDirId))
                .param("sortBy", "size")
                .param("sortOrder", "desc"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.items.length()").value(3))
            .andExpect(jsonPath("$.data.items[0].name").value("sub"))
            .andExpect(jsonPath("$.data.items[0].nodeType").value("DIR"))
            .andExpect(jsonPath("$.data.items[1].name").value("big.bin"))
            .andExpect(jsonPath("$.data.items[1].fileSize").value(4096))
            .andExpect(jsonPath("$.data.items[1].storageSourceId").value(sourceId))
            .andExpect(jsonPath("$.data.items[1].storageSourceName").value(sourceName))
            .andExpect(jsonPath("$.data.items[1].storageSourceType").value("LOCAL"))
            .andExpect(jsonPath("$.data.items[1].storageHealthStatus").value("UNVERIFIED"))
            .andExpect(jsonPath("$.data.items[2].name").value("notes.md"))
            .andExpect(jsonPath("$.data.items[2].mimeType").value("text/markdown"))
            .andReturn().getResponse().getContentAsString();
        assertThat(rawListResp).doesNotContain("encryptedConfig", "objectKey");

        String filteredResp = mockMvc.perform(get(VFS_API + "/children")
                .param("parentId", String.valueOf(mountedDirId))
                .param("keyword", "notes")
                .param("nodeType", "FILE"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.items.length()").value(1))
            .andExpect(jsonPath("$.data.items[0].name").value("notes.md"))
            .andReturn().getResponse().getContentAsString();
        long notesNodeId = objectMapper.readTree(filteredResp).path("data").path("items").get(0).path("id").asLong();

        mockMvc.perform(get(VFS_API + "/children").param("parentId", String.valueOf(notesNodeId)))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value(400));

        String detailResp = mockMvc.perform(get(VFS_API + "/nodes/{nodeId}", notesNodeId))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.id").value(notesNodeId))
            .andExpect(jsonPath("$.data.storageSourceName").value(sourceName))
            .andExpect(jsonPath("$.data.storageSourceType").value("LOCAL"))
            .andReturn().getResponse().getContentAsString();
        assertThat(detailResp).doesNotContain("encryptedConfig", "objectKey");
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
