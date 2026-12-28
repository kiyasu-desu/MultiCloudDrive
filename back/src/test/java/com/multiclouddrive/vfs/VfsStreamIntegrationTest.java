package com.multiclouddrive.vfs;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Map;
import java.util.Random;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * VFS 流式下载、RFC 9110 {@code Range} 预览、XSS 防护与读取降级端到端集成测试
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class VfsStreamIntegrationTest {

    /**
     * 集成测试专用命名前缀
     */
    private static final String TEST_PREFIX = "vfs-stream-it-";

    /**
     * 存储源接口基础路径
     */
    private static final String SOURCES_API = "/api/v1/sources";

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
     * 验证全量下载（含中文 RFC 5987）、多种 Range 206 分片预览、416 越界与 0 字节文件边界
     *
     * @param rootDir 本地存储源临时目录
     * @throws Exception 请求执行异常
     */
    @Test
    void shouldSupportFullDownloadPartialRanges416AndZeroByteFiles(@TempDir Path rootDir) throws Exception {
        long sourceId = createAndProbeLocalSource(TEST_PREFIX + "range", rootDir);
        byte[] content = new byte[1_000];
        new Random(20261229L).nextBytes(content);

        long fileNodeId = uploadFile(sourceId, "测试分片文件.bin", MediaType.APPLICATION_OCTET_STREAM_VALUE, content);
        long emptyNodeId = uploadFile(sourceId, "empty.txt", MediaType.TEXT_PLAIN_VALUE, new byte[0]);

        // 全量下载
        MvcResult fullDownload = mockMvc.perform(get(VFS_API + "/download/" + fileNodeId))
            .andExpect(request().asyncStarted())
            .andReturn();
        mockMvc.perform(asyncDispatch(fullDownload))
            .andExpect(status().isOk())
            .andExpect(header().string(HttpHeaders.ACCEPT_RANGES, "bytes"))
            .andExpect(header().string("X-Content-Type-Options", "nosniff"))
            .andExpect(header().string(HttpHeaders.CONTENT_DISPOSITION, containsString("attachment")))
            .andExpect(header().string(HttpHeaders.CONTENT_DISPOSITION, containsString("filename*=UTF-8''")))
            .andExpect(content().bytes(content));

        // 头段、中段、后缀与超尾截断 206 预览
        assertPartialPreview(fileNodeId, "bytes=0-99", 0, 99, content);
        assertPartialPreview(fileNodeId, "bytes=100-199", 100, 199, content);
        assertPartialPreview(fileNodeId, "bytes=-50", 950, 999, content);
        assertPartialPreview(fileNodeId, "bytes=0-524287", 0, 999, content);

        // 越界 416
        mockMvc.perform(get(VFS_API + "/preview/" + fileNodeId)
                .header(HttpHeaders.RANGE, "bytes=999999-"))
            .andExpect(status().isRequestedRangeNotSatisfiable())
            .andExpect(header().string(HttpHeaders.CONTENT_RANGE, "bytes */1000"))
            .andExpect(header().string(HttpHeaders.ACCEPT_RANGES, "bytes"))
            .andExpect(jsonPath("$.code").value(416));

        // 0 字节文件无 Range -> 200 空体
        MvcResult emptyAsync = mockMvc.perform(get(VFS_API + "/preview/" + emptyNodeId))
            .andExpect(request().asyncStarted())
            .andReturn();
        mockMvc.perform(asyncDispatch(emptyAsync))
            .andExpect(status().isOk())
            .andExpect(header().longValue(HttpHeaders.CONTENT_LENGTH, 0L))
            .andExpect(content().bytes(new byte[0]));

        // 0 字节文件带 Range -> 416
        mockMvc.perform(get(VFS_API + "/preview/" + emptyNodeId)
                .header(HttpHeaders.RANGE, "bytes=0-0"))
            .andExpect(status().isRequestedRangeNotSatisfiable())
            .andExpect(header().string(HttpHeaders.CONTENT_RANGE, "bytes */0"))
            .andExpect(jsonPath("$.code").value(416));
    }

    /**
     * 验证高危 HTML / SVG 文件内联预览强制降级为 text/plain + nosniff，下载接口保留原 MIME
     *
     * @param rootDir 本地存储源临时目录
     * @throws Exception 请求执行异常
     */
    @Test
    void shouldDowngradeHtmlAndSvgInlinePreviewWhilePreservingDownloadMime(@TempDir Path rootDir) throws Exception {
        long sourceId = createAndProbeLocalSource(TEST_PREFIX + "xss", rootDir);
        byte[] htmlBytes = "<script>alert(1)</script>".getBytes(StandardCharsets.UTF_8);
        byte[] svgBytes = "<svg xmlns=\"http://www.w3.org/2000/svg\"></svg>".getBytes(StandardCharsets.UTF_8);

        long htmlNodeId = uploadFile(sourceId, "evil.html", "text/html", htmlBytes);
        long svgNodeId = uploadFile(sourceId, "vector.svg", "image/svg+xml", svgBytes);

        assertInlineDowngradedToPlainText(htmlNodeId, htmlBytes);
        assertInlineDowngradedToPlainText(svgNodeId, svgBytes);

        assertDownloadKeepsOriginalMime(htmlNodeId, "text/html", htmlBytes);
        assertDownloadKeepsOriginalMime(svgNodeId, "image/svg+xml", svgBytes);
    }

    /**
     * 验证单文件缺失（404）不误降级存储源，存储挂载根不可达（503）触发 ONLINE -> DEGRADED
     *
     * @param dirA 源 A 目录（测试单文件缺失 404）
     * @param dirB 源 B 目录（测试根目录消失 503）
     * @throws Exception 请求执行或文件操作异常
     */
    @Test
    void shouldKeepOnlineOnMissingFile404AndDegradeOnUnavailableRoot503(
        @TempDir Path dirA,
        @TempDir Path dirB
    ) throws Exception {
        long sourceA = createAndProbeLocalSource(TEST_PREFIX + "missing-file", dirA);
        long sourceB = createAndProbeLocalSource(TEST_PREFIX + "missing-root", dirB);

        long nodeA = uploadFile(sourceA, "gone.txt", MediaType.TEXT_PLAIN_VALUE, "hello".getBytes(StandardCharsets.UTF_8));
        long nodeB = uploadFile(sourceB, "lost.txt", MediaType.TEXT_PLAIN_VALUE, "world".getBytes(StandardCharsets.UTF_8));

        // 模拟远端单文件被外部手工删除
        String objectKeyA = queryObjectKeyByNodeId(nodeA);
        Files.delete(dirA.resolve(objectKeyA));

        mockMvc.perform(get(VFS_API + "/preview/" + nodeA))
            .andExpect(status().isNotFound())
            .andExpect(jsonPath("$.code").value(404));
        assertThat(queryHealthStatus(sourceA)).isEqualTo("ONLINE");

        // 模拟整个存储源根目录不可达（触发 LocalStorageAdapter 503 STORAGE_UNAVAILABLE）
        deleteRecursively(dirB);

        mockMvc.perform(get(VFS_API + "/preview/" + nodeB))
            .andExpect(status().isServiceUnavailable())
            .andExpect(jsonPath("$.code").value(503));
        assertThat(queryHealthStatus(sourceB)).isEqualTo("DEGRADED");
    }

    private void assertPartialPreview(
        long nodeId,
        String rangeHeader,
        int expectedStart,
        int expectedEnd,
        byte[] fullContent
    ) throws Exception {
        byte[] expectedSlice = Arrays.copyOfRange(fullContent, expectedStart, expectedEnd + 1);
        String expectedContentRange = "bytes " + expectedStart + "-" + expectedEnd + "/" + fullContent.length;

        MvcResult asyncResult = mockMvc.perform(get(VFS_API + "/preview/" + nodeId)
                .header(HttpHeaders.RANGE, rangeHeader))
            .andExpect(request().asyncStarted())
            .andReturn();
        mockMvc.perform(asyncDispatch(asyncResult))
            .andExpect(status().isPartialContent())
            .andExpect(header().string(HttpHeaders.CONTENT_RANGE, expectedContentRange))
            .andExpect(header().string(HttpHeaders.ACCEPT_RANGES, "bytes"))
            .andExpect(header().string("X-Content-Type-Options", "nosniff"))
            .andExpect(header().string(HttpHeaders.CONTENT_DISPOSITION, containsString("inline")))
            .andExpect(content().bytes(expectedSlice));
    }

    private void assertInlineDowngradedToPlainText(long nodeId, byte[] expectedBytes) throws Exception {
        MvcResult asyncResult = mockMvc.perform(get(VFS_API + "/preview/" + nodeId))
            .andExpect(request().asyncStarted())
            .andReturn();
        mockMvc.perform(asyncDispatch(asyncResult))
            .andExpect(status().isOk())
            .andExpect(header().string(HttpHeaders.CONTENT_TYPE, containsString("text/plain")))
            .andExpect(header().string("X-Content-Type-Options", "nosniff"))
            .andExpect(header().string(HttpHeaders.CONTENT_DISPOSITION, containsString("inline")))
            .andExpect(content().bytes(expectedBytes));
    }

    private void assertDownloadKeepsOriginalMime(long nodeId, String expectedMime, byte[] expectedBytes) throws Exception {
        MvcResult asyncResult = mockMvc.perform(get(VFS_API + "/download/" + nodeId))
            .andExpect(request().asyncStarted())
            .andReturn();
        mockMvc.perform(asyncDispatch(asyncResult))
            .andExpect(status().isOk())
            .andExpect(header().string(HttpHeaders.CONTENT_TYPE, containsString(expectedMime)))
            .andExpect(header().string("X-Content-Type-Options", "nosniff"))
            .andExpect(header().string(HttpHeaders.CONTENT_DISPOSITION, containsString("attachment")))
            .andExpect(content().bytes(expectedBytes));
    }

    private long createAndProbeLocalSource(String name, Path rootDir) throws Exception {
        String body = objectMapper.writeValueAsString(Map.of(
            "name", name,
            "sourceType", "LOCAL",
            "basePath", rootDir.toAbsolutePath().toString(),
            "priorityWeight", 50
        ));
        String resp = mockMvc.perform(post(SOURCES_API)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();
        long sourceId = objectMapper.readTree(resp).path("data").path("id").asLong();
        mockMvc.perform(post(SOURCES_API + "/" + sourceId + "/test"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.sourceHealthStatus").value("ONLINE"));
        return sourceId;
    }

    private long uploadFile(long sourceId, String fileName, String contentType, byte[] bytes) throws Exception {
        MockMultipartFile file = new MockMultipartFile("file", fileName, contentType, bytes);
        String resp = mockMvc.perform(multipart(VFS_API + "/upload")
                .file(file)
                .param("storageSourceId", String.valueOf(sourceId)))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();
        return objectMapper.readTree(resp).path("data").path("node").path("id").asLong();
    }

    private String queryObjectKeyByNodeId(long nodeId) {
        return jdbcTemplate.queryForObject(
            "SELECT fo.object_key FROM virtual_node vn JOIN file_object fo ON vn.file_object_id = fo.id WHERE vn.id = ?",
            String.class,
            nodeId
        );
    }

    private String queryHealthStatus(long sourceId) {
        return jdbcTemplate.queryForObject(
            "SELECT health_status FROM storage_source WHERE id = ?",
            String.class,
            sourceId
        );
    }

    private void deleteRecursively(Path root) throws IOException {
        if (!Files.exists(root)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(root)) {
            for (Path path : walk.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        }
    }

    private void cleanUpTestData() {
        String pattern = TEST_PREFIX + "%";
        jdbcTemplate.update(
            "DELETE FROM virtual_node WHERE file_object_id IN ("
                + "SELECT id FROM file_object WHERE storage_source_id IN ("
                + "SELECT id FROM storage_source WHERE name LIKE ?))",
            pattern
        );
        jdbcTemplate.update(
            "DELETE FROM file_object WHERE storage_source_id IN ("
                + "SELECT id FROM storage_source WHERE name LIKE ?)",
            pattern
        );
        jdbcTemplate.update(
            "DELETE FROM storage_health_log WHERE storage_source_id IN ("
                + "SELECT id FROM storage_source WHERE name LIKE ?)",
            pattern
        );
        jdbcTemplate.update("DELETE FROM storage_source WHERE name LIKE ?", pattern);
    }
}
