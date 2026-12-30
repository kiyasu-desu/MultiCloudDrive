package com.multiclouddrive.dashboard;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** {@code GET /api/v1/dashboard/type-distribution} 端到端集成测试（真实 PostgreSQL + MockMvc） */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class DashboardTypeDistributionIntegrationTest {

    /** 测试数据名称前缀 */
    private static final String PREFIX = "dashboard-type-it-";
    /** MockMvc 测试入口 */
    @Autowired
    private MockMvc mockMvc;
    /** JSON 对象映射器 */
    @Autowired
    private ObjectMapper objectMapper;
    /** 数据库夹具与清理工具 */
    @Autowired
    private JdbcTemplate jdbcTemplate;

    /** 用例前清空相关表，保证全库聚合断言可重复 */
    @BeforeEach
    void setUp() {
        cleanUpTestData();
    }

    /** 用例后清空相关表 */
    @AfterEach
    void tearDown() {
        cleanUpTestData();
    }

    /** 验证全平台与单存储源文件类型分布、活跃目录可达性过滤、0 字节占比与脱敏 */
    @Test
    void shouldAggregateGlobalAndSingleSourceDistributionWithReachabilityAndRedaction() throws Exception {
        long s1 = createSource("s1");
        long s2 = createSource("s2");
        long d1 = createNode(0L, "DIR", "d1", null, "ACTIVE");
        long d2 = createNode(d1, "DIR", "d2", null, "ACTIVE");
        long report = createObject(s1, "o-report", 3000L, "Application/PDF; charset=UTF-8");
        long photo = createObject(s1, "o-photo", 2000L, "application/octet-stream");
        long video = createObject(s1, "o-video", 1200L, "video/mp4");
        long archive = createObject(s1, "o-archive", 1000L, "application/octet-stream");
        long code = createObject(s1, "o-code", 500L, "text/x-java-source");
        long hidden = createObject(s1, "o-hidden", 50L, "application/octet-stream");
        long paddedHidden = createObject(s1, "o-padded-hidden", 40L, "application/octet-stream");
        long noDot = createObject(s1, "o-nodot", 30L, "application/octet-stream");
        long trailingDot = createObject(s1, "o-trailing-dot", 20L, "application/octet-stream");
        long csv = createObject(s1, "o-csv", 10L, "text/csv");
        long empty = createObject(s1, "o-empty", 0L, "text/plain");
        long song = createObject(s2, "o-song", 1500L, "audio/mpeg");
        long notes = createObject(s2, "o-notes", 700L, "application/octet-stream");
        long recycledObj = createObject(s1, "o-recycled", 4000L, "application/pdf");
        long unreachableObj = createObject(s1, "o-unreachable", 800L, "image/png");
        long orphanObj = createObject(s1, "o-orphan", 900L, "application/zip");
        createNode(d2, "FILE", "report.PDF", report, "ACTIVE");
        createNode(0L, "FILE", "photo.JPG", photo, "ACTIVE");
        createNode(0L, "FILE", "clip.mp4", video, "ACTIVE");
        createNode(d1, "FILE", "archive.tar.gz", archive, "ACTIVE");
        createNode(0L, "FILE", "Main.JAVA", code, "ACTIVE");
        createExactNameNode(0L, "FILE", ".java", hidden, "ACTIVE");
        createExactNameNode(d1, "FILE", " .java ", paddedHidden, "ACTIVE");
        createExactNameNode(0L, "FILE", "README", noDot, "ACTIVE");
        createExactNameNode(0L, "FILE", "trailing.", trailingDot, "ACTIVE");
        createNode(0L, "FILE", "data.csv", csv, "ACTIVE");
        createNode(0L, "FILE", "empty.txt", empty, "ACTIVE");
        createNode(0L, "FILE", "song.mp3", song, "ACTIVE");
        createNode(0L, "FILE", "notes.md", notes, "ACTIVE");
        createNode(0L, "FILE", "recycled.pdf", recycledObj, "RECYCLED");
        long recycledDir = createNode(0L, "DIR", "r1", null, "RECYCLED");
        createNode(recycledDir, "FILE", "unreachable.png", unreachableObj, "ACTIVE");
        createNode(999_999L, "FILE", "orphan.zip", orphanObj, "ACTIVE");
        createNode(0L, "FILE", "purged.pdf", null, "PURGED");
        String globalBody = mockMvc.perform(get("/api/v1/dashboard/type-distribution"))
            .andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(globalBody).doesNotContain("encryptedConfig", "objectKey", "basePath", "dummy-encrypted-config");
        assertThat(globalBody).doesNotContain(PREFIX + "key", "/tmp/" + PREFIX);
        JsonNode global = objectMapper.readTree(globalBody).path("data");
        assertThat(global.path("storageSourceId").isNull()).isTrue();
        assertThat(global.path("storageSourceName").isNull()).isTrue();
        assertThat(global.path("totalFiles").asLong()).isEqualTo(13L);
        assertThat(global.path("totalBytes").asLong()).isEqualTo(10_050L);
        JsonNode categories = global.path("categories");
        assertThat(categories).hasSize(7);
        assertCategory(categories.get(0), "DOCUMENT", "文档", 4L, 3710L, 30.8D, 36.9D);
        assertCategory(categories.get(1), "IMAGE", "图片", 1L, 2000L, 7.7D, 19.9D);
        assertCategory(categories.get(2), "VIDEO", "视频", 1L, 1200L, 7.7D, 11.9D);
        assertCategory(categories.get(3), "AUDIO", "音频", 1L, 1500L, 7.7D, 14.9D);
        assertCategory(categories.get(4), "ARCHIVE", "压缩包", 1L, 1000L, 7.7D, 10.0D);
        assertCategory(categories.get(5), "CODE", "代码", 1L, 500L, 7.7D, 5.0D);
        assertCategory(categories.get(6), "OTHER", "其他", 4L, 140L, 30.8D, 1.4D);
        JsonNode top = global.path("topExtensions");
        assertThat(top).hasSize(8);
        assertExtension(top.get(0), "pdf", 1L, 3000L, 7.7D, 29.9D);
        assertExtension(top.get(1), "jpg", 1L, 2000L, 7.7D, 19.9D);
        assertExtension(top.get(2), "mp3", 1L, 1500L, 7.7D, 14.9D);
        assertExtension(top.get(3), "mp4", 1L, 1200L, 7.7D, 11.9D);
        assertExtension(top.get(4), "gz", 1L, 1000L, 7.7D, 10.0D);
        assertExtension(top.get(5), "md", 1L, 700L, 7.7D, 7.0D);
        assertExtension(top.get(6), "java", 1L, 500L, 7.7D, 5.0D);
        assertExtension(top.get(7), "", 4L, 140L, 30.8D, 1.4D);
        String sourceBody = mockMvc.perform(get("/api/v1/dashboard/type-distribution")
                .param("storageSourceId", String.valueOf(s2)))
            .andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(sourceBody).doesNotContain("encryptedConfig", "objectKey", "basePath", PREFIX + "key");
        JsonNode source = objectMapper.readTree(sourceBody).path("data");
        assertThat(source.path("storageSourceId").asLong()).isEqualTo(s2);
        assertThat(source.path("storageSourceName").asText()).isEqualTo(PREFIX + "s2");
        assertThat(source.path("totalFiles").asLong()).isEqualTo(2L);
        assertThat(source.path("totalBytes").asLong()).isEqualTo(2200L);
        assertCategory(source.path("categories").get(0), "DOCUMENT", "文档", 1L, 700L, 50.0D, 31.8D);
        assertCategory(source.path("categories").get(3), "AUDIO", "音频", 1L, 1500L, 50.0D, 68.2D);
        assertThat(source.path("topExtensions")).hasSize(2);
        assertExtension(source.path("topExtensions").get(0), "mp3", 1L, 1500L, 50.0D, 68.2D);
        assertExtension(source.path("topExtensions").get(1), "md", 1L, 700L, 50.0D, 31.8D);
    }

    /** 验证无文件存储源返回 7 个零值分类，以及非法 ID 400 / 不存在源 404 */
    @Test
    void shouldReturnZeroCategoriesForEmptySourceAndRejectInvalidParameters() throws Exception {
        long emptySource = createSource("empty");
        String body = mockMvc.perform(get("/api/v1/dashboard/type-distribution")
                .param("storageSourceId", String.valueOf(emptySource)))
            .andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(body).doesNotContain("encryptedConfig", "objectKey", "basePath");
        JsonNode data = objectMapper.readTree(body).path("data");
        assertThat(data.path("storageSourceId").asLong()).isEqualTo(emptySource);
        assertThat(data.path("storageSourceName").asText()).isEqualTo(PREFIX + "empty");
        assertThat(data.path("totalFiles").asLong()).isZero();
        assertThat(data.path("totalBytes").asLong()).isZero();
        assertThat(data.path("categories")).hasSize(7);
        for (JsonNode category : data.path("categories")) {
            assertThat(category.path("fileCount").asLong()).isZero();
            assertThat(category.path("totalBytes").asLong()).isZero();
            assertThat(category.path("countPercent").asDouble()).isZero();
            assertThat(category.path("sizePercent").asDouble()).isZero();
        }
        assertThat(data.path("topExtensions")).isEmpty();
        mockMvc.perform(get("/api/v1/dashboard/type-distribution").param("storageSourceId", "0"))
            .andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/v1/dashboard/type-distribution").param("storageSourceId", "-1"))
            .andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/v1/dashboard/type-distribution").param("storageSourceId", "abc"))
            .andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/v1/dashboard/type-distribution").param("storageSourceId", "999999"))
            .andExpect(status().isNotFound());
    }

    private void assertCategory(
        JsonNode node, String category, String label, long fileCount, long totalBytes,
        double countPercent, double sizePercent
    ) {
        assertThat(node.path("category").asText()).isEqualTo(category);
        assertThat(node.path("label").asText()).isEqualTo(label);
        assertThat(node.path("fileCount").asLong()).isEqualTo(fileCount);
        assertThat(node.path("totalBytes").asLong()).isEqualTo(totalBytes);
        assertThat(node.path("countPercent").asDouble()).isEqualTo(countPercent);
        assertThat(node.path("sizePercent").asDouble()).isEqualTo(sizePercent);
    }

    private void assertExtension(
        JsonNode node, String extension, long fileCount, long totalBytes, double countPercent, double sizePercent
    ) {
        assertThat(node.path("extension").asText()).isEqualTo(extension);
        assertThat(node.path("fileCount").asLong()).isEqualTo(fileCount);
        assertThat(node.path("totalBytes").asLong()).isEqualTo(totalBytes);
        assertThat(node.path("countPercent").asDouble()).isEqualTo(countPercent);
        assertThat(node.path("sizePercent").asDouble()).isEqualTo(sizePercent);
    }

    private long createSource(String suffix) {
        return jdbcTemplate.queryForObject(
            "INSERT INTO storage_source(name, source_type, base_path, encrypted_config, created_at, updated_at) "
                + "VALUES (?, 'LOCAL', ?, 'dummy-encrypted-config-for-redaction-test', NOW(), NOW()) RETURNING id",
            Long.class, PREFIX + suffix, "/tmp/" + PREFIX + suffix
        );
    }

    private long createObject(long sourceId, String suffix, long fileSize, String mimeType) {
        return jdbcTemplate.queryForObject(
            "INSERT INTO file_object(storage_source_id, object_key, file_size, mime_type, ref_count) "
                + "VALUES (?, ?, ?, ?, 1) RETURNING id",
            Long.class, sourceId, PREFIX + "key-" + suffix, fileSize, mimeType
        );
    }

    private long createNode(long parentId, String type, String name, Long fileObjectId, String status) {
        return createExactNameNode(parentId, type, PREFIX + name, fileObjectId, status);
    }

    private long createExactNameNode(long parentId, String type, String exactName, Long fileObjectId, String status) {
        return jdbcTemplate.queryForObject(
            "INSERT INTO virtual_node(parent_id, node_type, name, logical_path, file_object_id, status, deleted_at) "
                + "VALUES (?, ?, ?, ?, ?, ?, CASE WHEN ? = 'RECYCLED' THEN NOW() ELSE NULL END) RETURNING id",
            Long.class, parentId, type, exactName, "/" + exactName, fileObjectId, status, status
        );
    }

    private void cleanUpTestData() {
        jdbcTemplate.batchUpdate(
            "DELETE FROM operation_snapshot", "DELETE FROM dedup_task", "DELETE FROM virtual_node",
            "DELETE FROM file_object", "DELETE FROM storage_source"
        );
    }
}
