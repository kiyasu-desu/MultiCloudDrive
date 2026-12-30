package com.multiclouddrive.dedup;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.multiclouddrive.config.DedupAsyncConfig;
import com.multiclouddrive.dedup.entity.DedupTask;
import com.multiclouddrive.dedup.mapper.DedupTaskMapper;
import com.multiclouddrive.dedup.model.DedupTaskStatus;
import com.multiclouddrive.dedup.service.DedupTaskService;
import com.multiclouddrive.source.entity.StorageSource;
import com.multiclouddrive.source.mapper.StorageSourceMapper;
import com.multiclouddrive.storage.StorageConfigCodec;
import com.multiclouddrive.storage.model.HealthStatus;
import com.multiclouddrive.storage.model.StorageConfig;
import com.multiclouddrive.storage.model.StorageType;
import com.multiclouddrive.vfs.entity.FileObject;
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
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 查重异步任务调度、并发互斥自愈与 REST 接口端到端集成测试
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class DedupTaskIntegrationTest {

    /**
     * 集成测试专用命名前缀（不含 SQL 通配符）
     */
    private static final String TEST_PREFIX = "dedup-task-it-";

    /**
     * 异步任务等待收敛超时时间（毫秒）
     */
    private static final long ASYNC_WAIT_TIMEOUT_MS = 10_000L;

    /**
     * 异步任务轮询间隔（毫秒）
     */
    private static final long POLL_INTERVAL_MS = 50L;

    /**
     * MockMvc 测试入口
     */
    @Autowired
    private MockMvc mockMvc;

    /**
     * JSON 解析器
     */
    @Autowired
    private ObjectMapper objectMapper;

    /**
     * 查重异步任务执行器
     */
    @Autowired
    @Qualifier(DedupAsyncConfig.DEDUP_SCAN_TASK_EXECUTOR_BEAN)
    private ThreadPoolTaskExecutor dedupScanTaskExecutor;

    /**
     * 查重任务服务
     */
    @Autowired
    private DedupTaskService dedupTaskService;

    /**
     * 查重任务表 Mapper
     */
    @Autowired
    private DedupTaskMapper dedupTaskMapper;

    /**
     * 存储源表 Mapper
     */
    @Autowired
    private StorageSourceMapper storageSourceMapper;

    /**
     * 物理文件对象表 Mapper
     */
    @Autowired
    private FileObjectMapper fileObjectMapper;

    /**
     * 虚拟节点表 Mapper
     */
    @Autowired
    private VirtualNodeMapper virtualNodeMapper;

    /**
     * 存储配置加解密器
     */
    @Autowired
    private StorageConfigCodec storageConfigCodec;

    /**
     * 数据库清理工具
     */
    @Autowired
    private JdbcTemplate jdbcTemplate;

    /**
     * 当前用例创建的任务主键列表，供清理阶段精确删除
     */
    private final List<Long> createdTaskIds = new ArrayList<>();

    /**
     * 用例前清理历史残留测试数据
     */
    @BeforeEach
    void setUp() {
        awaitExecutorIdle();
        cleanUpTestData();
    }

    /**
     * 用例后严格等待线程池空闲再清理测试数据，防止异步线程读到已删记录
     */
    @AfterEach
    void tearDown() {
        awaitExecutorIdle();
        cleanUpTestData();
    }

    /**
     * 校验查重扫描线程池配置符合阿里规约及计划阈值
     */
    @Test
    void shouldConfigureNamedBoundedSingleThreadExecutor() {
        assertThat(dedupScanTaskExecutor.getThreadNamePrefix()).isEqualTo("mcd-dedup-scan-");
        assertThat(dedupScanTaskExecutor.getCorePoolSize()).isEqualTo(1);
        assertThat(dedupScanTaskExecutor.getMaxPoolSize()).isEqualTo(1);
        assertThat(dedupScanTaskExecutor.getQueueCapacity()).isEqualTo(1);
    }

    /**
     * 验证单源与全库扫描触发、轮询收敛、列表详情查询、参数拦截及响应脱敏全链路
     *
     * @param tempDir 临时本地存储目录
     * @throws Exception IO 或 MockMvc 异常
     */
    @Test
    void shouldRunScopedAndFullScansAndValidateRestContracts(@TempDir Path tempDir) throws Exception {
        StorageSource activeSource = createLocalSource("active", tempDir, HealthStatus.ONLINE);
        StorageSource disabledSource = createLocalSource("disabled", tempDir.resolve("disabled"), HealthStatus.DISABLED);
        byte[] dupContent = "dedup-task-it-duplicate-payload-content".getBytes(StandardCharsets.UTF_8);
        createLocalFile(activeSource.getId(), tempDir, "a.txt", dupContent);
        createLocalFile(activeSource.getId(), tempDir, "b.txt", dupContent);

        mockMvc.perform(post("/api/v1/dedup/scan")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"scopeSourceId\":0}"))
            .andExpect(status().isBadRequest());
        mockMvc.perform(post("/api/v1/dedup/scan")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"scopeSourceId\":999999}"))
            .andExpect(status().isNotFound());
        mockMvc.perform(post("/api/v1/dedup/scan")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"scopeSourceId\":" + disabledSource.getId() + "}"))
            .andExpect(status().isConflict());
        mockMvc.perform(get("/api/v1/dedup/tasks").param("limit", "0")).andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/v1/dedup/tasks").param("limit", "51")).andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/v1/dedup/tasks/0")).andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/v1/dedup/tasks/999999")).andExpect(status().isNotFound());

        String scopedRespBody = mockMvc.perform(post("/api/v1/dedup/scan")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"scopeSourceId\":" + activeSource.getId() + "}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.status").value("RUNNING"))
            .andExpect(jsonPath("$.data.scopeSourceName").value(activeSource.getName()))
            .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(scopedRespBody).doesNotContain("encryptedConfig", "objectKey");

        long scopedTaskId = objectMapper.readTree(scopedRespBody).path("data").path("id").asLong();
        createdTaskIds.add(scopedTaskId);
        JsonNode scopedDone = awaitTaskTerminal(scopedTaskId);
        assertThat(scopedDone.path("status").asText()).isEqualTo("COMPLETED");
        assertThat(scopedDone.path("scannedFiles").asInt()).isEqualTo(2);
        assertThat(scopedDone.path("duplicateGroups").asInt()).isEqualTo(1);
        assertThat(scopedDone.path("reclaimableBytes").asLong()).isEqualTo(dupContent.length);
        assertThat(scopedDone.path("durationMs").asLong()).isGreaterThanOrEqualTo(0L);
        assertThat(scopedDone.path("finishedAt").asText()).isNotBlank();

        // 依赖容量为 1 的有界队列吸收单线程退出交接窗口，不等待线程池完全空闲即可紧接发起下一轮扫描
        String fullRespBody = mockMvc.perform(post("/api/v1/dedup/scan"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.scopeSourceId").doesNotExist())
            .andExpect(jsonPath("$.data.status").value("RUNNING"))
            .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        long fullTaskId = objectMapper.readTree(fullRespBody).path("data").path("id").asLong();
        createdTaskIds.add(fullTaskId);
        assertThat(awaitTaskTerminal(fullTaskId).path("status").asText()).isEqualTo("COMPLETED");
        awaitExecutorIdle();

        String listBody = mockMvc.perform(get("/api/v1/dedup/tasks").param("limit", "5"))
            .andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(listBody).doesNotContain("encryptedConfig", "objectKey");
        JsonNode items = objectMapper.readTree(listBody).path("data");
        assertThat(items.size()).isGreaterThanOrEqualTo(2);
        assertThat(items.get(0).path("id").asLong()).isEqualTo(fullTaskId);
        assertThat(items.get(1).path("id").asLong()).isEqualTo(scopedTaskId);
    }

    /**
     * 验证数据库遗留 RUNNING 僵尸任务拦截新触发并在自愈收敛为 FAILED 后恢复可触发
     *
     * @param tempDir 临时本地存储目录
     * @throws Exception MockMvc 异常
     */
    @Test
    void shouldRejectWhenStaleRunningExistsAndRecoverToFailed(@TempDir Path tempDir) throws Exception {
        StorageSource source = createLocalSource("recover", tempDir, HealthStatus.ONLINE);
        DedupTask stale = new DedupTask();
        stale.setScopeSourceId(source.getId());
        stale.setStatus(DedupTaskStatus.RUNNING);
        stale.setScannedFiles(0);
        stale.setL1Candidates(0);
        stale.setL2Candidates(0);
        stale.setDuplicateGroups(0);
        stale.setReclaimableBytes(0L);
        stale.setStartedAt(Instant.now().truncatedTo(ChronoUnit.MICROS));
        dedupTaskMapper.insert(stale);
        createdTaskIds.add(stale.getId());

        mockMvc.perform(post("/api/v1/dedup/scan")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"scopeSourceId\":" + source.getId() + "}"))
            .andExpect(status().isConflict());

        assertThat(dedupTaskService.recoverStaleRunningTasks()).isGreaterThanOrEqualTo(1);
        mockMvc.perform(get("/api/v1/dedup/tasks/" + stale.getId()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.status").value("FAILED"))
            .andExpect(jsonPath("$.data.errorMessage").isNotEmpty())
            .andExpect(jsonPath("$.data.finishedAt").isNotEmpty());

        String nextBody = mockMvc.perform(post("/api/v1/dedup/scan")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"scopeSourceId\":" + source.getId() + "}"))
            .andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        long nextTaskId = objectMapper.readTree(nextBody).path("data").path("id").asLong();
        createdTaskIds.add(nextTaskId);
        assertThat(awaitTaskTerminal(nextTaskId).path("status").asText()).isEqualTo("COMPLETED");
    }

    private JsonNode awaitTaskTerminal(long taskId) throws Exception {
        long deadline = System.currentTimeMillis() + ASYNC_WAIT_TIMEOUT_MS;
        while (System.currentTimeMillis() < deadline) {
            String body = mockMvc.perform(get("/api/v1/dedup/tasks/" + taskId))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
            assertThat(body).doesNotContain("encryptedConfig", "objectKey");
            JsonNode data = objectMapper.readTree(body).path("data");
            if (!"RUNNING".equals(data.path("status").asText())) {
                return data;
            }
            Thread.sleep(POLL_INTERVAL_MS);
        }
        throw new AssertionError("等待查重任务收敛超时: taskId=" + taskId);
    }

    private void awaitExecutorIdle() {
        long deadline = System.currentTimeMillis() + ASYNC_WAIT_TIMEOUT_MS;
        while (System.currentTimeMillis() < deadline) {
            if (dedupScanTaskExecutor.getActiveCount() == 0) {
                return;
            }
            try {
                Thread.sleep(POLL_INTERVAL_MS);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    private StorageSource createLocalSource(String suffix, Path rootDir, HealthStatus status) throws IOException {
        Files.createDirectories(rootDir);
        StorageConfig config = StorageConfig.builder()
            .sourceType(StorageType.LOCAL)
            .basePath(rootDir.toAbsolutePath().toString())
            .build();
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        StorageSource source = new StorageSource();
        source.setName(TEST_PREFIX + suffix);
        source.setSourceType(StorageType.LOCAL);
        source.setBasePath(rootDir.toAbsolutePath().toString());
        source.setEncryptedConfig(storageConfigCodec.encryptConfig(config));
        source.setTotalBytes(1024L * 1024L);
        source.setUsedBytes(0L);
        source.setPriorityWeight(100);
        source.setHealthStatus(status);
        source.setCreatedAt(now);
        source.setUpdatedAt(now);
        storageSourceMapper.insert(source);
        return source;
    }

    private void createLocalFile(Long sourceId, Path rootDir, String fileName, byte[] content) throws IOException {
        Files.write(rootDir.resolve(fileName), content);
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        FileObject fo = new FileObject();
        fo.setStorageSourceId(sourceId);
        fo.setObjectKey(fileName);
        fo.setFileSize((long) content.length);
        fo.setRefCount(1);
        fo.setCreatedAt(now);
        fileObjectMapper.insert(fo);

        VirtualNode node = new VirtualNode();
        node.setParentId(0L);
        node.setName(TEST_PREFIX + fileName);
        node.setNodeType(VirtualNodeType.FILE);
        node.setLogicalPath("/" + TEST_PREFIX + fileName);
        node.setFileObjectId(fo.getId());
        node.setStatus(VirtualNodeStatus.ACTIVE);
        node.setCreatedAt(now);
        node.setUpdatedAt(now);
        virtualNodeMapper.insert(node);
    }

    private void cleanUpTestData() {
        for (Long taskId : createdTaskIds) {
            jdbcTemplate.update("DELETE FROM dedup_task WHERE id = ?", taskId);
        }
        createdTaskIds.clear();
        jdbcTemplate.update(
            "DELETE FROM dedup_task WHERE scope_source_id IN (SELECT id FROM storage_source WHERE name LIKE ?)",
            TEST_PREFIX + "%"
        );
        jdbcTemplate.update("DELETE FROM virtual_node WHERE name LIKE ?", TEST_PREFIX + "%");
        jdbcTemplate.update(
            "DELETE FROM file_object WHERE storage_source_id IN (SELECT id FROM storage_source WHERE name LIKE ?)",
            TEST_PREFIX + "%"
        );
        jdbcTemplate.update("DELETE FROM storage_source WHERE name LIKE ?", TEST_PREFIX + "%");
    }
}
