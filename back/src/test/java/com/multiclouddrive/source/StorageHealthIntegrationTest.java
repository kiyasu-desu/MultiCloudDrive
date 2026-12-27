package com.multiclouddrive.source;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.multiclouddrive.config.StorageHealthSchedulingConfig;
import com.multiclouddrive.source.entity.StorageHealthLog;
import com.multiclouddrive.source.mapper.StorageSourceMapper;
import com.multiclouddrive.source.service.StorageHealthService;
import com.multiclouddrive.storage.model.HealthStatus;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 存储源健康探活状态机、表单预检与采样日志端到端集成测试
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class StorageHealthIntegrationTest {

    /**
     * 测试存储源名称前缀
     */
    private static final String TEST_NAME_PREFIX = "health-it-";

    /**
     * 存储源集合接口路径
     */
    private static final String SOURCES_API = "/api/v1/sources";

    /**
     * 保存前连通性预检接口路径
     */
    private static final String TEST_CONNECTION_API = "/api/v1/sources/test-connection";

    /**
     * 已保存存储源探活接口路径模板
     */
    private static final String SOURCE_TEST_API = "/api/v1/sources/{id}/test";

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
     * PostgreSQL 数据库校验与清理工具
     */
    @Autowired
    private JdbcTemplate jdbcTemplate;

    /**
     * 存储源 Mapper
     */
    @Autowired
    private StorageSourceMapper storageSourceMapper;

    /**
     * 存储源健康探活服务
     */
    @Autowired
    private StorageHealthService storageHealthService;

    /**
     * Spring 应用上下文
     */
    @Autowired
    private ApplicationContext applicationContext;

    /**
     * 用例执行前预清理测试前缀残留数据
     */
    @BeforeEach
    void setUp() {
        cleanUpTestData();
    }

    /**
     * 用例执行后清理测试前缀产生的存储源及级联日志数据
     */
    @AfterEach
    void tearDown() {
        cleanUpTestData();
    }

    /**
     * 验证预检不落库、真实目录可达/失效/恢复状态机流转、采样日志倒序与停用源拦截
     *
     * @param tempDir JUnit 临时本地存储目录
     * @throws Exception MockMvc 或文件操作异常
     */
    @Test
    void shouldCompletePrecheckProbeStateMachineAndLogPersistence(@TempDir Path tempDir) throws Exception {
        String precheckBody = objectMapper.writeValueAsString(Map.of(
            "sourceType", "LOCAL",
            "basePath", tempDir.toString()
        ));
        mockMvc.perform(post(TEST_CONNECTION_API)
                .contentType(MediaType.APPLICATION_JSON)
                .content(precheckBody))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.reachable").value(true))
            .andExpect(jsonPath("$.data.probeStatus").value("ONLINE"))
            .andExpect(jsonPath("$.data.sourceHealthStatus").value("ONLINE"));

        Integer countAfterPrecheck = jdbcTemplate.queryForObject(
            "SELECT COUNT(1) FROM storage_source WHERE name LIKE ?",
            Integer.class,
            TEST_NAME_PREFIX + "%"
        );
        assertThat(countAfterPrecheck).isZero();

        long sourceId = createLocalSource(TEST_NAME_PREFIX + "local", tempDir);

        mockMvc.perform(post(SOURCE_TEST_API, sourceId))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.reachable").value(true))
            .andExpect(jsonPath("$.data.probeStatus").value("ONLINE"))
            .andExpect(jsonPath("$.data.sourceHealthStatus").value("ONLINE"));

        Long recordedTotalBytes = jdbcTemplate.queryForObject(
            "SELECT total_bytes FROM storage_source WHERE id = ?",
            Long.class,
            sourceId
        );
        assertThat(recordedTotalBytes).isNotNull().isPositive();
        assertThat(storageHealthService.listRecentLogs(sourceId, null)).hasSize(1);

        Files.deleteIfExists(tempDir);

        mockMvc.perform(post(SOURCE_TEST_API, sourceId))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.reachable").value(false))
            .andExpect(jsonPath("$.data.probeStatus").value("OFFLINE"))
            .andExpect(jsonPath("$.data.sourceHealthStatus").value("DEGRADED"))
            .andExpect(jsonPath("$.data.totalBytes").value(recordedTotalBytes));

        mockMvc.perform(post(SOURCE_TEST_API, sourceId))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.reachable").value(false))
            .andExpect(jsonPath("$.data.probeStatus").value("OFFLINE"))
            .andExpect(jsonPath("$.data.sourceHealthStatus").value("OFFLINE"));

        Files.createDirectories(tempDir);

        mockMvc.perform(post(SOURCE_TEST_API, sourceId))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.reachable").value(true))
            .andExpect(jsonPath("$.data.probeStatus").value("ONLINE"))
            .andExpect(jsonPath("$.data.sourceHealthStatus").value("ONLINE"));

        List<StorageHealthLog> logs = storageHealthService.listRecentLogs(sourceId, null);
        assertThat(logs)
            .extracting(StorageHealthLog::getProbeStatus)
            .containsExactly(
                HealthStatus.ONLINE,
                HealthStatus.OFFLINE,
                HealthStatus.OFFLINE,
                HealthStatus.ONLINE
            );

        mockMvc.perform(patch(SOURCE_STATUS_API, sourceId)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"enabled\":false}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.healthStatus").value("DISABLED"));

        mockMvc.perform(post(SOURCE_TEST_API, sourceId))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value(409));

        mockMvc.perform(patch(SOURCE_STATUS_API, sourceId)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"enabled\":true}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.healthStatus").value("UNVERIFIED"));

        mockMvc.perform(post(SOURCE_TEST_API, sourceId))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.reachable").value(true))
            .andExpect(jsonPath("$.data.probeStatus").value("ONLINE"))
            .andExpect(jsonPath("$.data.sourceHealthStatus").value("ONLINE"));
    }

    /**
     * 验证真实 PostgreSQL 上已纳管文件字节汇总 SQL 在零行与多行场景下均准确返回
     *
     * @param tempDir JUnit 临时本地存储目录
     * @throws Exception MockMvc 执行异常
     */
    @Test
    void shouldSumManagedFileBytesAccuratelyInPostgreSql(@TempDir Path tempDir) throws Exception {
        long sourceId = createLocalSource(TEST_NAME_PREFIX + "sum", tempDir);
        assertThat(storageSourceMapper.sumManagedFileBytes(sourceId)).isZero();

        jdbcTemplate.update(
            "INSERT INTO file_object (storage_source_id, object_key, file_size) VALUES (?, ?, ?), (?, ?, ?)",
            sourceId, "obj-1", 1024L,
            sourceId, "obj-2", 2048L
        );
        assertThat(storageSourceMapper.sumManagedFileBytes(sourceId)).isEqualTo(3072L);
    }

    /**
     * 验证测试环境默认关闭定时调度器、编辑态预检、错误码及批量巡检跳过停用源
     *
     * @param tempDir JUnit 临时本地存储目录
     * @throws Exception MockMvc 或文件操作异常
     */
    @Test
    void shouldSupportEditModePrecheckBatchSweepAndDisableSchedulerInTestProfile(@TempDir Path tempDir) throws Exception {
        assertThat(applicationContext.getBeansOfType(StorageHealthSchedulingConfig.class)).isEmpty();

        long enabledId = createLocalSource(TEST_NAME_PREFIX + "enabled", tempDir);
        long disabledId = createLocalSource(TEST_NAME_PREFIX + "disabled", tempDir);
        mockMvc.perform(patch(SOURCE_STATUS_API, disabledId)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"enabled\":false}"))
            .andExpect(status().isOk());

        String editPrecheck = objectMapper.writeValueAsString(Map.of(
            "sourceId", enabledId,
            "basePath", tempDir.toString()
        ));
        mockMvc.perform(post(TEST_CONNECTION_API)
                .contentType(MediaType.APPLICATION_JSON)
                .content(editPrecheck))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.reachable").value(true))
            .andExpect(jsonPath("$.data.probeStatus").value("ONLINE"));

        String mismatchType = objectMapper.writeValueAsString(Map.of(
            "sourceId", enabledId,
            "sourceType", "S3",
            "basePath", "/"
        ));
        mockMvc.perform(post(TEST_CONNECTION_API)
                .contentType(MediaType.APPLICATION_JSON)
                .content(mismatchType))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value(400));

        mockMvc.perform(post(SOURCE_TEST_API, 999999L))
            .andExpect(status().isNotFound())
            .andExpect(jsonPath("$.code").value(404));

        int swept = storageHealthService.probeAllEnabledSources();
        assertThat(swept).isGreaterThanOrEqualTo(1);
        assertThat(storageHealthService.listRecentLogs(enabledId, null)).hasSize(1);
        assertThat(storageHealthService.listRecentLogs(disabledId, null)).isEmpty();
    }

    private long createLocalSource(String name, Path dir) throws Exception {
        String body = objectMapper.writeValueAsString(Map.of(
            "name", name,
            "sourceType", "LOCAL",
            "basePath", dir.toString(),
            "priorityWeight", 60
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
            "DELETE FROM file_object WHERE storage_source_id IN (SELECT id FROM storage_source WHERE name LIKE ?)",
            TEST_NAME_PREFIX + "%"
        );
        jdbcTemplate.update("DELETE FROM storage_source WHERE name LIKE ?", TEST_NAME_PREFIX + "%");
    }
}
