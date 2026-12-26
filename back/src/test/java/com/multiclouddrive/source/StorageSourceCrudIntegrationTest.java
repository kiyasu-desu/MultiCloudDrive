package com.multiclouddrive.source;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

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
     * 测试存储源名称前缀，便于用例结束后清理
     */
    private static final String TEST_NAME_PREFIX = "__crud_it_";

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private JdbcTemplate jdbcTemplate;

    @AfterEach
    void tearDown() {
        jdbcTemplate.update(
            "DELETE FROM file_object WHERE storage_source_id IN (SELECT id FROM storage_source WHERE name LIKE ?)",
            TEST_NAME_PREFIX + "%"
        );
        jdbcTemplate.update("DELETE FROM storage_source WHERE name LIKE ?", TEST_NAME_PREFIX + "%");
    }

    @Test
    void shouldCompleteCrudEncryptMaskResetAndDeleteProtectionFlow() throws Exception {
        String s3Name = TEST_NAME_PREFIX + "s3";
        String createBody = """
            {"name":"%s","sourceType":"S3","basePath":"demo/dir","priorityWeight":75,
             "quotaBytes":1048576,"endpoint":"http://localhost:9000","region":"us-east-1",
             "bucket":"it-bucket","accessKey":"AKIA1234567890","secretKey":"it-super-secret-value","pathStyleAccess":true}
            """.formatted(s3Name);

        String createResp = mockMvc.perform(post("/api/v1/sources").contentType(MediaType.APPLICATION_JSON).content(createBody))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.basePath").value("/demo/dir"))
            .andExpect(jsonPath("$.data.healthStatus").value("UNVERIFIED"))
            .andExpect(jsonPath("$.data.maskedAccessKey").value("AK****90"))
            .andExpect(jsonPath("$.data.secretKeyConfigured").value(true))
            .andReturn().getResponse().getContentAsString();
        assertThat(createResp).doesNotContain("it-super-secret-value", "encryptedConfig", "AKIA1234567890");
        long sourceId = objectMapper.readTree(createResp).path("data").path("id").asLong();

        String cipherInDb = jdbcTemplate.queryForObject("SELECT encrypted_config FROM storage_source WHERE id = ?", String.class, sourceId);
        assertThat(cipherInDb).startsWith("v1:").doesNotContain("it-super-secret-value", "AKIA1234567890");

        mockMvc.perform(get("/api/v1/sources"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data[?(@.id == " + sourceId + ")].name").value(s3Name));
        mockMvc.perform(post("/api/v1/sources").contentType(MediaType.APPLICATION_JSON).content(createBody))
            .andExpect(status().isConflict());

        jdbcTemplate.update("UPDATE storage_source SET health_status = 'ONLINE', last_latency_ms = 42, last_probed_at = NOW() WHERE id = ?", sourceId);
        String updateBody = """
            {"name":"%s","basePath":"/demo/updated","priorityWeight":90,"endpoint":"http://localhost:19000","region":"us-east-1","bucket":"it-bucket"}
            """.formatted(s3Name);
        mockMvc.perform(put("/api/v1/sources/{id}", sourceId).contentType(MediaType.APPLICATION_JSON).content(updateBody))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.healthStatus").value("UNVERIFIED"))
            .andExpect(jsonPath("$.data.lastLatencyMs").doesNotExist())
            .andExpect(jsonPath("$.data.lastProbedAt").doesNotExist())
            .andExpect(jsonPath("$.data.secretKeyConfigured").value(true));
        assertThat(jdbcTemplate.queryForObject("SELECT last_latency_ms FROM storage_source WHERE id = ?", Integer.class, sourceId)).isNull();

        mockMvc.perform(patch("/api/v1/sources/{id}/status", sourceId).contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":false}"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.healthStatus").value("DISABLED"));
        mockMvc.perform(patch("/api/v1/sources/{id}/status", sourceId).contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":true}"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.healthStatus").value("UNVERIFIED"));

        jdbcTemplate.update("INSERT INTO file_object (storage_source_id, object_key, file_size) VALUES (?, 'a/b.txt', 12)", sourceId);
        mockMvc.perform(delete("/api/v1/sources/{id}", sourceId)).andExpect(status().isConflict());
        jdbcTemplate.update("DELETE FROM file_object WHERE storage_source_id = ?", sourceId);
        mockMvc.perform(delete("/api/v1/sources/{id}", sourceId)).andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/sources/{id}", sourceId)).andExpect(status().isNotFound());
    }

    @Test
    void shouldRejectInvalidPayloadWith400() throws Exception {
        mockMvc.perform(post("/api/v1/sources").contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"\",\"sourceType\":\"S3\",\"priorityWeight\":150}"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value(400));
    }
}
