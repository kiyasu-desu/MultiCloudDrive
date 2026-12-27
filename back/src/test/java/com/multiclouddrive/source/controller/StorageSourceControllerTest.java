package com.multiclouddrive.source.controller;

import com.multiclouddrive.common.exception.GlobalExceptionHandler;
import com.multiclouddrive.security.CredentialCryptoException;
import com.multiclouddrive.source.dto.StorageProbeResponse;
import com.multiclouddrive.source.dto.StorageSourceResponse;
import com.multiclouddrive.source.dto.StorageSourceSaveRequest;
import com.multiclouddrive.source.service.StorageHealthService;
import com.multiclouddrive.source.service.StorageSourceService;
import com.multiclouddrive.storage.model.HealthStatus;
import com.multiclouddrive.storage.model.StorageType;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.sql.SQLException;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * {@link StorageSourceController} 与 {@link GlobalExceptionHandler} Web MVC 切片测试
 */
@WebMvcTest(controllers = StorageSourceController.class)
@Import(GlobalExceptionHandler.class)
class StorageSourceControllerTest {

    /**
     * 模拟 MVC 请求执行器
     */
    @Autowired
    private MockMvc mockMvc;

    /**
     * 模拟的存储源业务管理服务
     */
    @MockitoBean
    private StorageSourceService storageSourceService;

    /**
     * 模拟的存储源健康探活服务
     */
    @MockitoBean
    private StorageHealthService storageHealthService;

    /**
     * 验证查询全部与单个存储源接口正常路由并返回脱敏字段
     *
     * @throws Exception MockMvc 执行异常
     */
    @Test
    void shouldListAndGetSourcesViaRestEndpoints() throws Exception {
        StorageSourceResponse sample = buildSampleResponse(HealthStatus.UNVERIFIED);
        when(storageSourceService.listSources()).thenReturn(List.of(sample));
        when(storageSourceService.getSource(1L)).thenReturn(sample);

        mockMvc.perform(get("/api/v1/sources"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value(200))
            .andExpect(jsonPath("$.data[0].id").value(1))
            .andExpect(jsonPath("$.data[0].maskedAccessKey").value("AK****90"))
            .andExpect(jsonPath("$.data[0].secretKeyConfigured").value(true))
            .andExpect(jsonPath("$.data[0].passwordConfigured").value(false));

        mockMvc.perform(get("/api/v1/sources/1"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value(200))
            .andExpect(jsonPath("$.data.name").value("MinIO 归档"))
            .andExpect(jsonPath("$.data.maskedAccessKey").value("AK****90"))
            .andExpect(jsonPath("$.data.secretKeyConfigured").value(true))
            .andExpect(jsonPath("$.data.passwordConfigured").value(false));
    }

    /**
     * 验证新增、更新、启停切换与删除接口路由及参数绑定
     *
     * @throws Exception MockMvc 执行异常
     */
    @Test
    void shouldCreateUpdateToggleStatusAndDeleteSource() throws Exception {
        StorageSourceResponse created = buildSampleResponse(HealthStatus.UNVERIFIED);
        StorageSourceResponse disabled = buildSampleResponse(HealthStatus.DISABLED);
        when(storageSourceService.createSource(any(StorageSourceSaveRequest.class))).thenReturn(created);
        when(storageSourceService.updateSource(eq(1L), any(StorageSourceSaveRequest.class))).thenReturn(created);
        when(storageSourceService.updateEnabledStatus(1L, false)).thenReturn(disabled);

        String savePayload = """
            {
              "name": "MinIO 归档",
              "sourceType": "S3",
              "basePath": "/archive",
              "priorityWeight": 80,
              "quotaBytes": 1048576,
              "endpoint": "http://localhost:9000",
              "region": "us-east-1",
              "bucket": "demo-bucket",
              "accessKey": "AKIA1234567890",
              "secretKey": "demo-secret-placeholder",
              "pathStyleAccess": true
            }
            """;

        mockMvc.perform(post("/api/v1/sources")
                .contentType(MediaType.APPLICATION_JSON)
                .content(savePayload))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value(200))
            .andExpect(jsonPath("$.data.id").value(1));

        mockMvc.perform(put("/api/v1/sources/1")
                .contentType(MediaType.APPLICATION_JSON)
                .content(savePayload))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value(200))
            .andExpect(jsonPath("$.data.id").value(1));

        mockMvc.perform(patch("/api/v1/sources/1/status")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"enabled\":false}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value(200))
            .andExpect(jsonPath("$.data.healthStatus").value("DISABLED"));

        mockMvc.perform(delete("/api/v1/sources/1"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value(200));

        verify(storageSourceService).createSource(any(StorageSourceSaveRequest.class));
        verify(storageSourceService).updateSource(eq(1L), any(StorageSourceSaveRequest.class));
        verify(storageSourceService).updateEnabledStatus(1L, false);
        verify(storageSourceService).deleteSource(1L);
    }

    /**
     * 验证非法新增参数与空启用状态被 Bean Validation 拦截并返回 400
     *
     * @throws Exception MockMvc 执行异常
     */
    @Test
    void shouldRejectInvalidCreateAndStatusPayloadsWith400() throws Exception {
        mockMvc.perform(post("/api/v1/sources")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"\",\"sourceType\":\"S3\",\"priorityWeight\":150,\"quotaBytes\":-1}"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value(400));

        mockMvc.perform(patch("/api/v1/sources/1/status")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"enabled\":null}"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value(400));

        verifyNoInteractions(storageSourceService);
    }

    /**
     * 验证凭证加解密异常对外固定返回脱敏 500 提示且不泄露内部环境变量名
     *
     * @throws Exception MockMvc 执行异常
     */
    @Test
    void shouldSanitizeCredentialCryptoExceptionTo500WithoutLeakingInternalDetails() throws Exception {
        when(storageSourceService.listSources())
            .thenThrow(new CredentialCryptoException("凭证加密主密钥未配置，请设置环境变量 MCD_CRYPTO_MASTER_KEY"));

        String responseBody = mockMvc.perform(get("/api/v1/sources"))
            .andExpect(status().isInternalServerError())
            .andExpect(jsonPath("$.code").value(500))
            .andExpect(jsonPath("$.message").value("凭证加解密处理异常，请检查服务端安全配置"))
            .andReturn()
            .getResponse()
            .getContentAsString();

        assertThat(responseBody).doesNotContain("MCD_CRYPTO_MASTER_KEY");
    }

    /**
     * 验证不同 SQLState 的数据库完整性异常精准映射为 409、400 或 500
     *
     * @throws Exception MockMvc 执行异常
     */
    @Test
    void shouldMapDataIntegrityViolationsBySqlState() throws Exception {
        when(storageSourceService.listSources())
            .thenThrow(new DuplicateKeyException("duplicate key"))
            .thenThrow(new DataIntegrityViolationException("fk violation", new SQLException("fk", "23503")))
            .thenThrow(new DataIntegrityViolationException("not null", new SQLException("null", "23502")))
            .thenThrow(new DataIntegrityViolationException("too long", new SQLException("len", "22001")))
            .thenThrow(new DataIntegrityViolationException("other", new SQLException("syntax", "42000")));

        mockMvc.perform(get("/api/v1/sources"))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value(409));

        mockMvc.perform(get("/api/v1/sources"))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value(409));

        mockMvc.perform(get("/api/v1/sources"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value(400));

        mockMvc.perform(get("/api/v1/sources"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value(400));

        mockMvc.perform(get("/api/v1/sources"))
            .andExpect(status().isInternalServerError())
            .andExpect(jsonPath("$.code").value(500));
    }

    /**
     * 验证保存前连通性预检与已保存源健康探活接口路由及请求脱敏
     *
     * @throws Exception MockMvc 执行异常
     */
    @Test
    void shouldTestConnectionAndProbeSavedSourceViaRestEndpoints() throws Exception {
        Instant now = Instant.parse("2026-12-27T09:00:00Z");
        StorageProbeResponse precheck = new StorageProbeResponse(
            1L, Boolean.TRUE, HealthStatus.ONLINE, HealthStatus.ONLINE,
            28L, 1048576L, 4096L, "S3 存储桶可达", now
        );
        StorageProbeResponse degraded = new StorageProbeResponse(
            1L, Boolean.FALSE, HealthStatus.OFFLINE, HealthStatus.DEGRADED,
            1500L, 1048576L, 4096L, "S3 存储源连接失败", now
        );
        when(storageHealthService.testConnection(any(StorageSourceSaveRequest.class), eq(1L))).thenReturn(precheck);
        when(storageHealthService.probeSource(1L)).thenReturn(degraded);

        mockMvc.perform(post("/api/v1/sources/test-connection")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"sourceId\":1,\"sourceType\":\"S3\",\"endpoint\":\"http://localhost:9000\",\"bucket\":\"demo\"}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value(200))
            .andExpect(jsonPath("$.data.reachable").value(true))
            .andExpect(jsonPath("$.data.probeStatus").value("ONLINE"))
            .andExpect(jsonPath("$.data.sourceHealthStatus").value("ONLINE"))
            .andExpect(jsonPath("$.data.latencyMs").value(28))
            .andExpect(jsonPath("$.data.totalBytes").value(1048576))
            .andExpect(jsonPath("$.data.usedBytes").value(4096));

        mockMvc.perform(post("/api/v1/sources/1/test"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value(200))
            .andExpect(jsonPath("$.data.reachable").value(false))
            .andExpect(jsonPath("$.data.probeStatus").value("OFFLINE"))
            .andExpect(jsonPath("$.data.sourceHealthStatus").value("DEGRADED"));

        StorageSourceController.ConnectionTestRequest redacted = new StorageSourceController.ConnectionTestRequest(
            1L, "S3", "/", 1024L, "http://user:embed-pass@localhost:9000", "us-east-1", "demo",
            "plain-ak-1234", "plain-sk-5678", Boolean.TRUE, "dav-user", "plain-dav-pass"
        );
        assertThat(redacted.toString())
            .doesNotContain("embed-pass")
            .doesNotContain("plain-ak-1234")
            .doesNotContain("plain-sk-5678")
            .doesNotContain("plain-dav-pass");

        verify(storageHealthService).testConnection(any(StorageSourceSaveRequest.class), eq(1L));
        verify(storageHealthService).probeSource(1L);
    }

    /**
     * 验证非法连通性预检请求参数被 Bean Validation 拦截并返回 400
     *
     * @throws Exception MockMvc 执行异常
     */
    @Test
    void shouldRejectInvalidConnectionTestPayloadWith400() throws Exception {
        mockMvc.perform(post("/api/v1/sources/test-connection")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"sourceId\":0,\"quotaBytes\":-1}"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value(400));

        verifyNoInteractions(storageHealthService);
    }

    private StorageSourceResponse buildSampleResponse(HealthStatus status) {
        Instant now = Instant.parse("2026-12-27T00:00:00Z");
        return new StorageSourceResponse(
            1L,
            "MinIO 归档",
            StorageType.S3,
            "/archive",
            1048576L,
            0L,
            1048576L,
            80,
            status,
            null,
            null,
            now,
            now,
            "http://localhost:9000",
            "us-east-1",
            "demo-bucket",
            "AK****90",
            Boolean.TRUE,
            null,
            Boolean.TRUE,
            Boolean.FALSE
        );
    }
}
