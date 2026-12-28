package com.multiclouddrive.vfs;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.multiclouddrive.common.api.ErrorCode;
import com.multiclouddrive.common.exception.BusinessException;
import com.multiclouddrive.vfs.dto.VfsUploadResponse;
import com.multiclouddrive.vfs.service.VfsUploadService;
import com.multiclouddrive.vfs.support.FileHashSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * VFS 智能路由流式上传、双哈希入库、容量累加与并发补偿删除端到端集成测试
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class VfsUploadIntegrationTest {

    /**
     * 集成测试专用命名前缀
     */
    private static final String TEST_PREFIX = "vfs-upload-it-";

    /**
     * 存储源接口基础路径
     */
    private static final String SOURCES_API = "/api/v1/sources";

    /**
     * VFS 接口基础路径
     */
    private static final String VFS_API = "/api/v1/vfs";

    /**
     * NIST 0 字节标准 SHA-256 摘要值
     */
    private static final String EMPTY_SHA256 = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855";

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
     * 上传服务
     */
    @Autowired
    private VfsUploadService vfsUploadService;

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
     * 验证智能自动路由选盘、双哈希落库、容量累加、目录可见以及合法 0 字节文件显式上传
     *
     * @param dirA 本地存储源 A 临时目录
     * @param dirB 本地存储源 B 临时目录（高权重）
     * @throws Exception 请求执行、文件读取或序列化异常
     */
    @Test
    void shouldAutoRouteUploadVerifyDualHashesAndAllowZeroByteExplicitUpload(
        @TempDir Path dirA,
        @TempDir Path dirB
    ) throws Exception {
        long sourceA = createAndProbeLocalSource(TEST_PREFIX + "src-a", dirA, 20);
        long sourceB = createAndProbeLocalSource(TEST_PREFIX + "src-b", dirB, 95);
        long usedBytesBeforeA = queryUsedBytes(sourceA);
        long usedBytesBeforeB = queryUsedBytes(sourceB);
        long parentDirId = createDirectory(0L, TEST_PREFIX + "docs");

        byte[] payload = new byte[10_000];
        new Random(20261229L).nextBytes(payload);
        MockMultipartFile file = new MockMultipartFile("file", "report.bin", "application/octet-stream", payload);

        String responseBody = mockMvc.perform(multipart(VFS_API + "/upload")
                .file(file)
                .param("parentId", String.valueOf(parentDirId)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value(200))
            .andExpect(jsonPath("$.data.autoRouted").value(true))
            .andExpect(jsonPath("$.data.node.storageSourceId").value(sourceB))
            .andExpect(jsonPath("$.data.node.logicalPath").value("/" + TEST_PREFIX + "docs/report.bin"))
            .andExpect(jsonPath("$.data.node.objectKey").doesNotExist())
            .andExpect(jsonPath("$.data.encryptedConfig").doesNotExist())
            .andReturn()
            .getResponse()
            .getContentAsString();

        JsonNode data = objectMapper.readTree(responseBody).path("data");
        long nodeId = data.path("node").path("id").asLong();
        Long fileObjectId = jdbcTemplate.queryForObject(
            "SELECT file_object_id FROM virtual_node WHERE id = ?", Long.class, nodeId
        );
        Map<String, Object> fileRow = jdbcTemplate.queryForMap(
            "SELECT storage_source_id, object_key, file_size, quick_hash, sha256, ref_count FROM file_object WHERE id = ?",
            fileObjectId
        );
        String expectedQuickHash = FileHashSupport.computeQuickHashFromBytes(payload);
        String expectedSha256 = FileHashSupport.computeFullSha256(new ByteArrayInputStream(payload));

        assertThat(((Number) fileRow.get("storage_source_id")).longValue()).isEqualTo(sourceB);
        assertThat(((Number) fileRow.get("file_size")).longValue()).isEqualTo(payload.length);
        assertThat(fileRow.get("quick_hash")).isEqualTo(expectedQuickHash);
        assertThat(fileRow.get("sha256")).isEqualTo(expectedSha256);
        assertThat(((Number) fileRow.get("ref_count")).intValue()).isEqualTo(1);

        Path writtenFile = dirB.resolve(String.valueOf(fileRow.get("object_key")));
        assertThat(Files.readAllBytes(writtenFile)).isEqualTo(payload);

        long usedBytesAfterB = queryUsedBytes(sourceB);
        assertThat(usedBytesAfterB).isEqualTo(usedBytesBeforeB + payload.length);

        mockMvc.perform(get(VFS_API + "/children").param("parentId", String.valueOf(parentDirId)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.items[0].name").value("report.bin"))
            .andExpect(jsonPath("$.data.items[0].storageSourceId").value(sourceB));

        // 显式指定源 A 上传合法 0 字节文件
        MockMultipartFile emptyFile = new MockMultipartFile("file", "empty.txt", "text/plain", new byte[0]);
        String emptyBody = mockMvc.perform(multipart(VFS_API + "/upload")
                .file(emptyFile)
                .param("parentId", String.valueOf(parentDirId))
                .param("storageSourceId", String.valueOf(sourceA)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.autoRouted").value(false))
            .andExpect(jsonPath("$.data.node.storageSourceId").value(sourceA))
            .andExpect(jsonPath("$.data.node.fileSize").value(0))
            .andReturn()
            .getResponse()
            .getContentAsString();

        long emptyNodeId = objectMapper.readTree(emptyBody).path("data").path("node").path("id").asLong();
        String emptyObjectSha = jdbcTemplate.queryForObject(
            "SELECT fo.sha256 FROM virtual_node vn JOIN file_object fo ON vn.file_object_id = fo.id WHERE vn.id = ?",
            String.class,
            emptyNodeId
        );
        assertThat(emptyObjectSha).isEqualTo(EMPTY_SHA256);
        assertThat(queryUsedBytes(sourceA)).isEqualTo(usedBytesBeforeA);
        assertThat(listRegularFiles(dirA)).hasSize(1);
        assertThat(Files.size(listRegularFiles(dirA).getFirst())).isZero();
    }

    /**
     * 验证重复上传重名冲突以及并发上传同名文件时零孤儿物理文件残留
     *
     * @param dir 本地存储源临时目录
     * @throws Exception 请求执行、线程同步或文件检查异常
     */
    @Test
    void shouldRejectDuplicateAndCompensateOrphanFilesUnderConcurrentRace(@TempDir Path dir) throws Exception {
        long sourceId = createAndProbeLocalSource(TEST_PREFIX + "race", dir, 80);
        long parentDirId = createDirectory(0L, TEST_PREFIX + "race-dir");

        // 并发上传同名文件 race.bin
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(2);
        AtomicInteger successCount = new AtomicInteger();
        AtomicInteger conflictCount = new AtomicInteger();
        AtomicReference<Throwable> unexpectedError = new AtomicReference<>();

        Runnable task = () -> {
            ready.countDown();
            try {
                if (!start.await(5, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("等待并发起跑超时");
                }
                MockMultipartFile raceFile = new MockMultipartFile(
                    "file", "race.bin", "application/octet-stream", new byte[]{1, 2, 3, 4, 5}
                );
                VfsUploadResponse resp = vfsUploadService.uploadFile(parentDirId, raceFile, sourceId);
                if (resp != null && resp.node() != null) {
                    successCount.incrementAndGet();
                }
            } catch (BusinessException ex) {
                if (ex.getErrorCode() == ErrorCode.CONFLICT) {
                    conflictCount.incrementAndGet();
                } else {
                    unexpectedError.compareAndSet(null, ex);
                }
            } catch (Throwable ex) {
                unexpectedError.compareAndSet(null, ex);
            } finally {
                done.countDown();
            }
        };

        Thread t1 = new Thread(task, "vfs-upload-race-1");
        Thread t2 = new Thread(task, "vfs-upload-race-2");
        t1.start();
        t2.start();
        assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
        start.countDown();
        assertThat(done.await(10, TimeUnit.SECONDS)).isTrue();

        assertThat(unexpectedError.get()).isNull();
        assertThat(successCount.get()).isEqualTo(1);
        assertThat(conflictCount.get()).isEqualTo(1);

        Integer nodeCount = jdbcTemplate.queryForObject(
            "SELECT COUNT(1) FROM virtual_node WHERE parent_id = ? AND name = 'race.bin' AND status = 'ACTIVE'",
            Integer.class,
            parentDirId
        );
        Integer fileObjCount = jdbcTemplate.queryForObject(
            "SELECT COUNT(1) FROM file_object WHERE storage_source_id = ?",
            Integer.class,
            sourceId
        );
        assertThat(nodeCount).isEqualTo(1);
        assertThat(fileObjCount).isEqualTo(1);
        assertThat(listRegularFiles(dir)).hasSize(1);

        // 再次同步上传同名文件应被快速拒绝且物理目录文件数不变
        MockMultipartFile dupFile = new MockMultipartFile("file", "race.bin", "application/octet-stream", new byte[]{9});
        mockMvc.perform(multipart(VFS_API + "/upload")
                .file(dupFile)
                .param("parentId", String.valueOf(parentDirId))
                .param("storageSourceId", String.valueOf(sourceId)))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value(409));
        assertThat(listRegularFiles(dir)).hasSize(1);
    }

    /**
     * 验证未探活 UNVERIFIED 源拒写且零落盘，DEGRADED 源允许显式上传但被自动路由排除
     *
     * @param unverifiedDir 未探活存储源目录
     * @param degradedDir   降级存储源目录
     * @throws Exception 请求执行或文件检查异常
     */
    @Test
    void shouldEnforceStorageSourceEligibilityForUnverifiedAndDegradedSources(
        @TempDir Path unverifiedDir,
        @TempDir Path degradedDir
    ) throws Exception {
        long unverifiedId = createLocalSource(TEST_PREFIX + "unverified", unverifiedDir, 90);
        long degradedId = createAndProbeLocalSource(TEST_PREFIX + "degraded", degradedDir, 90);
        jdbcTemplate.update("UPDATE storage_source SET health_status = 'DEGRADED' WHERE id = ?", degradedId);

        MockMultipartFile file = new MockMultipartFile("file", "probe.txt", "text/plain", "ok".getBytes());

        mockMvc.perform(multipart(VFS_API + "/upload")
                .file(file)
                .param("storageSourceId", String.valueOf(unverifiedId)))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value(409));
        assertThat(listRegularFiles(unverifiedDir)).isEmpty();

        // 自动路由不应选中 DEGRADED 源
        mockMvc.perform(multipart(VFS_API + "/upload").file(file))
            .andExpect(status().isServiceUnavailable())
            .andExpect(jsonPath("$.code").value(503));
        assertThat(listRegularFiles(degradedDir)).isEmpty();

        // 显式指定 DEGRADED 源允许写入
        mockMvc.perform(multipart(VFS_API + "/upload")
                .file(file)
                .param("storageSourceId", String.valueOf(degradedId)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.autoRouted").value(false))
            .andExpect(jsonPath("$.data.node.storageSourceId").value(degradedId));
        assertThat(listRegularFiles(degradedDir)).hasSize(1);
    }

    private long createAndProbeLocalSource(String name, Path rootDir, int priorityWeight) throws Exception {
        long id = createLocalSource(name, rootDir, priorityWeight);
        mockMvc.perform(post(SOURCES_API + "/" + id + "/test"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.sourceHealthStatus").value("ONLINE"));
        return id;
    }

    private long createLocalSource(String name, Path rootDir, int priorityWeight) throws Exception {
        String body = objectMapper.writeValueAsString(Map.of(
            "name", name,
            "sourceType", "LOCAL",
            "basePath", rootDir.toAbsolutePath().toString(),
            "priorityWeight", priorityWeight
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

    private long createDirectory(long parentId, String name) throws Exception {
        String body = objectMapper.writeValueAsString(Map.of("parentId", parentId, "name", name));
        String resp = mockMvc.perform(post(VFS_API + "/mkdir")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();
        return objectMapper.readTree(resp).path("data").path("id").asLong();
    }

    private long queryUsedBytes(long sourceId) {
        Long usedBytes = jdbcTemplate.queryForObject(
            "SELECT used_bytes FROM storage_source WHERE id = ?", Long.class, sourceId
        );
        assertThat(usedBytes).isNotNull();
        return usedBytes;
    }

    private List<Path> listRegularFiles(Path rootDir) throws IOException {
        try (Stream<Path> walk = Files.walk(rootDir)) {
            return walk.filter(Files::isRegularFile).toList();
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
        jdbcTemplate.update("DELETE FROM virtual_node WHERE logical_path LIKE ?", "/" + pattern);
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
