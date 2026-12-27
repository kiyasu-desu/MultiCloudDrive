package com.multiclouddrive.source;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 存储源 CRUD 端到端集成测试（真实 PostgreSQL 16 + MockMvc）
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class StorageSourceCrudIntegrationTest {

    /**
     * 测试存储源名称前缀
     */
    private static final String TEST_NAME_PREFIX = "crud-it-";

    /**
     * 存储源集合接口路径
     */
    private static final String SOURCES_API = "/api/v1/sources";

    /**
     * 单个存储源资源接口路径模板
     */
    private static final String SOURCE_BY_ID_API = "/api/v1/sources/{id}";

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
     * 用例执行前预清理测试前缀残留数据，避免异常中断引发偶发 409
     */
    @BeforeEach
    void setUp() {
        cleanUpTestData();
    }

    /**
     * 清理当前测试前缀产生的 file_object 与 storage_source 记录
     */
    @AfterEach
    void tearDown() {
        cleanUpTestData();
    }

    private void cleanUpTestData() {
        jdbcTemplate.update(
            "DELETE FROM file_object WHERE storage_source_id IN (SELECT id FROM storage_source WHERE name LIKE ?)",
            TEST_NAME_PREFIX + "%"
        );
        jdbcTemplate.update("DELETE FROM storage_source WHERE name LIKE ?", TEST_NAME_PREFIX + "%");
    }

    /**
     * 验证 S3 存储源完整 CRUD、密文落库、脱敏回显、清空配额、重置探活指标、位置保护与防误删闭环
     *
     * @throws Exception MockMvc 执行异常
     */
    @Test
    void shouldCompleteCrudEncryptMaskResetAndDeleteProtectionFlow() throws Exception {
        String s3Name = TEST_NAME_PREFIX + "s3";
        String createBody = """
            {"name":"%s","sourceType":"S3","basePath":"demo/dir","priorityWeight":75,
             "quotaBytes":1048576,"endpoint":"http://localhost:9000","region":"us-east-1",
             "bucket":"it-bucket","accessKey":"AKIA1234567890","secretKey":"it-super-secret-value","pathStyleAccess":true}
            """.formatted(s3Name);

        String createResp = mockMvc.perform(post(SOURCES_API).contentType(MediaType.APPLICATION_JSON).content(createBody))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.basePath").value("/demo/dir"))
            .andExpect(jsonPath("$.data.healthStatus").value("UNVERIFIED"))
            .andExpect(jsonPath("$.data.maskedAccessKey").value("AK****90"))
            .andExpect(jsonPath("$.data.secretKeyConfigured").value(true))
            .andReturn().getResponse().getContentAsString();
        assertThat(createResp).doesNotContain("it-super-secret-value", "encryptedConfig", "AKIA1234567890");
        long sourceId = objectMapper.readTree(createResp).path("data").path("id").asLong();

        String cipherInDb = queryEncryptedConfig(sourceId);
        assertThat(cipherInDb).startsWith("v1:").doesNotContain("it-super-secret-value", "AKIA1234567890");

        mockMvc.perform(get(SOURCES_API))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data[?(@.id == " + sourceId + ")].name").value(s3Name));
        mockMvc.perform(get(SOURCE_BY_ID_API, sourceId))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.id").value(sourceId))
            .andExpect(jsonPath("$.data.name").value(s3Name))
            .andExpect(jsonPath("$.data.maskedAccessKey").value("AK****90"))
            .andExpect(jsonPath("$.data.quotaBytes").value(1048576))
            .andExpect(jsonPath("$.data.totalBytes").value(1048576));
        mockMvc.perform(post(SOURCES_API).contentType(MediaType.APPLICATION_JSON).content(createBody))
            .andExpect(status().isConflict());

        jdbcTemplate.update(
            "UPDATE storage_source SET health_status = 'ONLINE', last_latency_ms = 42, last_probed_at = NOW() WHERE id = ?",
            sourceId
        );
        String updateBody = """
            {"name":"%s","basePath":"/demo/updated","priorityWeight":90,"endpoint":"http://localhost:19000","region":"us-east-1","bucket":"it-bucket"}
            """.formatted(s3Name);
        mockMvc.perform(put(SOURCE_BY_ID_API, sourceId).contentType(MediaType.APPLICATION_JSON).content(updateBody))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.healthStatus").value("UNVERIFIED"))
            .andExpect(jsonPath("$.data.lastLatencyMs").doesNotExist())
            .andExpect(jsonPath("$.data.lastProbedAt").doesNotExist())
            .andExpect(jsonPath("$.data.quotaBytes").doesNotExist())
            .andExpect(jsonPath("$.data.totalBytes").value(0))
            .andExpect(jsonPath("$.data.secretKeyConfigured").value(true));
        assertThat(jdbcTemplate.queryForObject("SELECT last_latency_ms FROM storage_source WHERE id = ?", Integer.class, sourceId)).isNull();

        mockMvc.perform(patch(SOURCE_STATUS_API, sourceId).contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":false}"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.healthStatus").value("DISABLED"));
        mockMvc.perform(patch(SOURCE_STATUS_API, sourceId).contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":true}"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.healthStatus").value("UNVERIFIED"));

        jdbcTemplate.update("INSERT INTO file_object (storage_source_id, object_key, file_size) VALUES (?, 'a/b.txt', 12)", sourceId);
        String movePathBody = """
            {"name":"%s","basePath":"/demo/moved","priorityWeight":90,"endpoint":"http://localhost:19000","region":"us-east-1","bucket":"it-bucket"}
            """.formatted(s3Name);
        mockMvc.perform(put(SOURCE_BY_ID_API, sourceId).contentType(MediaType.APPLICATION_JSON).content(movePathBody))
            .andExpect(status().isConflict());
        String migrateHostBody = """
            {"name":"%s","basePath":"/demo/updated","priorityWeight":90,"endpoint":"https://minio.example.com:9443","region":"us-east-1","bucket":"it-bucket"}
            """.formatted(s3Name);
        mockMvc.perform(put(SOURCE_BY_ID_API, sourceId).contentType(MediaType.APPLICATION_JSON).content(migrateHostBody))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.endpoint").value("https://minio.example.com:9443"));
        mockMvc.perform(delete(SOURCE_BY_ID_API, sourceId)).andExpect(status().isConflict());

        jdbcTemplate.update("DELETE FROM file_object WHERE storage_source_id = ?", sourceId);
        mockMvc.perform(delete(SOURCE_BY_ID_API, sourceId)).andExpect(status().isOk());
        mockMvc.perform(get(SOURCE_BY_ID_API, sourceId)).andExpect(status().isNotFound());
    }

    /**
     * 验证本地存储路径锚定与容量规则，以及 WebDAV 凭据脱敏与挂载路径变更保护
     *
     * @throws Exception MockMvc 执行异常
     */
    @Test
    void shouldPersistLocalAndWebDavSourcesWithNormalizedPathsAndMaskedCredentials() throws Exception {
        String localName = TEST_NAME_PREFIX + "local";
        String expectedLocalPath = Path.of("data/it-local").toAbsolutePath().normalize().toString();
        String localBody = """
            {"name":"%s","sourceType":"LOCAL","basePath":"data/sub/../it-local","priorityWeight":60,"quotaBytes":4096}
            """.formatted(localName);

        String localResp = mockMvc.perform(post(SOURCES_API).contentType(MediaType.APPLICATION_JSON).content(localBody))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.basePath").value(expectedLocalPath))
            .andExpect(jsonPath("$.data.quotaBytes").value(4096))
            .andExpect(jsonPath("$.data.totalBytes").value(0))
            .andReturn().getResponse().getContentAsString();
        long localId = objectMapper.readTree(localResp).path("data").path("id").asLong();

        mockMvc.perform(get(SOURCE_BY_ID_API, localId))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.basePath").value(expectedLocalPath))
            .andExpect(jsonPath("$.data.totalBytes").value(0));

        String davName = TEST_NAME_PREFIX + "dav";
        String davBody = """
            {"name":"%s","sourceType":"WEBDAV","basePath":"/","priorityWeight":55,
             "endpoint":"http://localhost:5244/dav/demo","username":"dav-user","password":"dav-secret-placeholder"}
            """.formatted(davName);
        String davResp = mockMvc.perform(post(SOURCES_API).contentType(MediaType.APPLICATION_JSON).content(davBody))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.passwordConfigured").value(true))
            .andExpect(jsonPath("$.data.username").value("dav-user"))
            .andReturn().getResponse().getContentAsString();
        assertThat(davResp).doesNotContain("dav-secret-placeholder", "encryptedConfig");
        long davId = objectMapper.readTree(davResp).path("data").path("id").asLong();

        String davCipher = queryEncryptedConfig(davId);
        assertThat(davCipher).startsWith("v1:").doesNotContain("dav-secret-placeholder");

        jdbcTemplate.update("INSERT INTO file_object (storage_source_id, object_key, file_size) VALUES (?, 'doc/a.txt', 24)", davId);
        String changeMountBody = """
            {"name":"%s","basePath":"/","priorityWeight":55,
             "endpoint":"http://localhost:5244/dav/other","username":"dav-user"}
            """.formatted(davName);
        mockMvc.perform(put(SOURCE_BY_ID_API, davId).contentType(MediaType.APPLICATION_JSON).content(changeMountBody))
            .andExpect(status().isConflict());

        String migrateEquivalentBody = """
            {"name":"%s","basePath":"/","priorityWeight":55,
             "endpoint":"https://dav.example.com:8443/dav/demo/","username":"dav-user"}
            """.formatted(davName);
        mockMvc.perform(put(SOURCE_BY_ID_API, davId).contentType(MediaType.APPLICATION_JSON).content(migrateEquivalentBody))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.endpoint").value("https://dav.example.com:8443/dav/demo/"))
            .andExpect(jsonPath("$.data.passwordConfigured").value(true));
    }

    /**
     * 验证非法参数、空归一化本地路径及含子路径 S3 端点均端到端返回 400
     *
     * @throws Exception MockMvc 执行异常
     */
    @Test
    void shouldRejectInvalidPayloadsWith400() throws Exception {
        mockMvc.perform(post(SOURCES_API).contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"\",\"sourceType\":\"S3\",\"priorityWeight\":150}"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value(400));

        String dotLocalBody = """
            {"name":"%sbad-local","sourceType":"LOCAL","basePath":".","priorityWeight":50}
            """.formatted(TEST_NAME_PREFIX);
        mockMvc.perform(post(SOURCES_API).contentType(MediaType.APPLICATION_JSON).content(dotLocalBody))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value(400));

        String s3SubPathBody = """
            {"name":"%sbad-s3","sourceType":"S3","basePath":"/","priorityWeight":50,
             "endpoint":"http://localhost:9000/prefix","bucket":"it-bucket","accessKey":"AK123456","secretKey":"SK123456"}
            """.formatted(TEST_NAME_PREFIX);
        mockMvc.perform(post(SOURCES_API).contentType(MediaType.APPLICATION_JSON).content(s3SubPathBody))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value(400));
    }

    private String queryEncryptedConfig(long sourceId) {
        return jdbcTemplate.queryForObject(
            "SELECT encrypted_config FROM storage_source WHERE id = ?",
            String.class,
            sourceId
        );
    }
}
