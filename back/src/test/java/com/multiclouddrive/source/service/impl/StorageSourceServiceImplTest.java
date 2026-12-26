package com.multiclouddrive.source.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.multiclouddrive.common.api.ErrorCode;
import com.multiclouddrive.common.exception.BusinessException;
import com.multiclouddrive.config.CryptoProperties;
import com.multiclouddrive.security.AesGcmCredentialCryptoServiceImpl;
import com.multiclouddrive.source.dto.StorageSourceResponse;
import com.multiclouddrive.source.dto.StorageSourceSaveRequest;
import com.multiclouddrive.source.entity.StorageSource;
import com.multiclouddrive.source.mapper.StorageSourceMapper;
import com.multiclouddrive.storage.StorageConfigCodec;
import com.multiclouddrive.storage.adapter.S3StorageAdapter;
import com.multiclouddrive.storage.model.HealthStatus;
import com.multiclouddrive.storage.model.StorageConfig;
import com.multiclouddrive.storage.model.StorageType;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.nio.file.Path;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link StorageSourceServiceImpl} 单元测试
 */
@ExtendWith(MockitoExtension.class)
class StorageSourceServiceImplTest {

    /**
     * 仅测试使用的固定 32 字节 Base64 密钥
     */
    private static final String TEST_MASTER_KEY = "MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=";

    @Mock
    private StorageSourceMapper storageSourceMapper;
    @Mock
    private S3StorageAdapter s3StorageAdapter;

    private StorageConfigCodec storageConfigCodec;
    private StorageSourceServiceImpl service;

    @BeforeAll
    static void initMybatisPlusTableInfo() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), StorageSource.class);
    }

    @BeforeEach
    void setUp() {
        CryptoProperties props = new CryptoProperties();
        props.setMasterKey(TEST_MASTER_KEY);
        storageConfigCodec = new StorageConfigCodec(new AesGcmCredentialCryptoServiceImpl(props), new ObjectMapper());
        service = new StorageSourceServiceImpl(storageSourceMapper, storageConfigCodec, s3StorageAdapter);
    }

    @Test
    void shouldCreateS3SourceWithEncryptedConfigAndMaskedResponse() {
        when(storageSourceMapper.selectCount(any())).thenReturn(0L);
        stubInsertId(10L);
        StorageSourceSaveRequest req = s3Req("MinIO 归档桶", "s3", "archive/sub", 80, 1024L, "http://localhost:9000", "  AKIA1234567890  ", "  s3-secret-key  ");
        assertThat(req.toString()).doesNotContain("AKIA1234567890").doesNotContain("s3-secret-key");

        StorageSourceResponse resp = service.createSource(req);
        ArgumentCaptor<StorageSource> captor = ArgumentCaptor.forClass(StorageSource.class);
        verify(storageSourceMapper).insert(captor.capture());
        StorageSource saved = captor.getValue();
        assertThat(saved.getBasePath()).isEqualTo("/archive/sub");
        assertThat(saved.getHealthStatus()).isEqualTo(HealthStatus.UNVERIFIED);
        assertThat(saved.getEncryptedConfig()).startsWith("v1:").doesNotContain("AKIA1234567890").doesNotContain("s3-secret-key");

        StorageConfig decrypted = storageConfigCodec.decryptConfig(10L, StorageType.S3, saved.getBasePath(), saved.getEncryptedConfig());
        assertThat(decrypted.getAccessKey()).isEqualTo("  AKIA1234567890  ");
        assertThat(decrypted.getSecretKey()).isEqualTo("  s3-secret-key  ");
        assertThat(resp.maskedAccessKey()).isEqualTo("  ****  ");
        assertThat(resp.secretKeyConfigured()).isTrue();
        assertThat(resp.passwordConfigured()).isFalse();
    }

    @Test
    void shouldCreateLocalSourceWithNormalizedDirectoryPath() {
        when(storageSourceMapper.selectCount(any())).thenReturn(0L);
        stubInsertId(1L);
        StorageSourceResponse resp = service.createSource(localReq("本地测试盘", "data/sub/../files", null));
        assertThat(resp.sourceType()).isEqualTo(StorageType.LOCAL);
        assertThat(resp.basePath()).isEqualTo(Path.of("data/files").normalize().toString());
        assertThat(resp.priorityWeight()).isEqualTo(50);
    }

    @Test
    void shouldRejectInvalidAndDuplicateRequests() {
        assertErrorCode(() -> service.createSource(localReq("bad-local", "   ", 50)), ErrorCode.BAD_REQUEST);
        assertErrorCode(() -> service.createSource(localReq("bad-weight", "data", 101)), ErrorCode.BAD_REQUEST);
        StorageSourceSaveRequest embedded = davReq("bad-dav", "http://user:pass@localhost:5244/dav", "user", "pass");
        assertThat(embedded.toString()).doesNotContain("user:pass");
        assertThatThrownBy(() -> service.createSource(embedded))
            .isInstanceOf(BusinessException.class)
            .satisfies(ex -> {
                assertThat(((BusinessException) ex).getErrorCode()).isEqualTo(ErrorCode.BAD_REQUEST);
                assertThat(ex.getMessage()).doesNotContain("pass");
            });
        when(storageSourceMapper.selectCount(any())).thenReturn(1L);
        assertErrorCode(() -> service.createSource(localReq("dup", "data", 50)), ErrorCode.CONFLICT);
    }

    @Test
    void shouldKeepCredentialsAndStatusOrResetWhenEndpointChanged() {
        StorageSource s3 = buildStoredS3Source(2L);
        when(storageSourceMapper.selectById(2L)).thenReturn(s3);
        when(storageSourceMapper.selectCount(any())).thenReturn(0L);

        StorageSourceResponse metaUpdated = service.updateSource(2L, s3Req("MinIO 新名称", "S3", "/archive", 90, 2048L, "http://localhost:9000", null, "   "));
        assertThat(metaUpdated.healthStatus()).isEqualTo(HealthStatus.ONLINE);
        assertThat(metaUpdated.lastLatencyMs()).isEqualTo(35);
        assertThat(metaUpdated.totalBytes()).isEqualTo(2048L);
        verify(s3StorageAdapter, never()).evictClient(any());

        StorageSourceResponse connUpdated = service.updateSource(2L, s3Req("MinIO", null, "/new-prefix", 80, null, "http://localhost:19000", null, null));
        assertThat(connUpdated.healthStatus()).isEqualTo(HealthStatus.UNVERIFIED);
        assertThat(connUpdated.lastLatencyMs()).isNull();
        assertThat(connUpdated.lastProbedAt()).isNull();
        verify(s3StorageAdapter).evictClient(2L);
        verify(storageSourceMapper, org.mockito.Mockito.times(2)).update(isNull(), any());
    }

    @Test
    void shouldHandleTypeChangeAndWebDavPasswordRetention() {
        when(storageSourceMapper.selectById(4L)).thenReturn(buildStoredS3Source(4L));
        assertErrorCode(() -> service.updateSource(4L, localReq("s3", "data", 50)), ErrorCode.BAD_REQUEST);

        StorageSource dav = new StorageSource();
        dav.setId(5L);
        dav.setName("WebDAV");
        dav.setSourceType(StorageType.WEBDAV);
        dav.setBasePath("/");
        dav.setPriorityWeight(50);
        dav.setHealthStatus(HealthStatus.ONLINE);
        dav.setTotalBytes(0L);
        dav.setUsedBytes(0L);
        dav.setEncryptedConfig(storageConfigCodec.encryptConfig(StorageConfig.builder()
            .sourceId(5L).sourceType(StorageType.WEBDAV).basePath("/")
            .endpoint("http://localhost:5244/dav").username("old-user").password("old-pass").build()));
        when(storageSourceMapper.selectById(5L)).thenReturn(dav);
        when(storageSourceMapper.selectCount(any())).thenReturn(0L);

        // 同用户名传空串 "" 须保留原密码，换用户名不传密码须抛 400
        service.updateSource(5L, davReq("WebDAV", "http://localhost:5244/dav", "old-user", ""));
        assertThat(storageConfigCodec.decryptConfig(5L, StorageType.WEBDAV, "/", dav.getEncryptedConfig()).getPassword()).isEqualTo("old-pass");
        assertErrorCode(() -> service.updateSource(5L, davReq("WebDAV", "http://localhost:5244/dav", "new-user", null)), ErrorCode.BAD_REQUEST);
    }

    @Test
    void shouldSwitchStatusProtectDeleteAndLoadDecryptedConfig() {
        StorageSource s3 = buildStoredS3Source(6L);
        when(storageSourceMapper.selectById(6L)).thenReturn(s3);
        assertThat(service.updateEnabledStatus(6L, false).healthStatus()).isEqualTo(HealthStatus.DISABLED);
        verify(s3StorageAdapter).evictClient(6L);
        assertThat(service.updateEnabledStatus(6L, true).healthStatus()).isEqualTo(HealthStatus.UNVERIFIED);

        when(storageSourceMapper.countFileObjects(6L)).thenReturn(2L);
        assertErrorCode(() -> service.deleteSource(6L), ErrorCode.CONFLICT);
        verify(storageSourceMapper, never()).deleteById(6L);

        when(storageSourceMapper.countFileObjects(6L)).thenReturn(0L);
        service.deleteSource(6L);
        verify(storageSourceMapper).deleteById(6L);

        assertThat(service.loadDecryptedConfig(6L).getSecretKey()).isEqualTo("origin-secret-key");
        when(storageSourceMapper.selectById(999L)).thenReturn(null);
        assertErrorCode(() -> service.loadDecryptedConfig(999L), ErrorCode.NOT_FOUND);
    }

    private void stubInsertId(Long id) {
        doAnswer(inv -> {
            ((StorageSource) inv.getArgument(0)).setId(id);
            return 1;
        })
            .when(storageSourceMapper).insert(any(StorageSource.class));
    }

    private void assertErrorCode(org.assertj.core.api.ThrowableAssert.ThrowingCallable call, ErrorCode expected) {
        assertThatThrownBy(call).isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode()).isEqualTo(expected);
    }

    private StorageSourceSaveRequest localReq(String name, String basePath, Integer weight) {
        return new StorageSourceSaveRequest(name, "LOCAL", basePath, weight, null, null, null, null, null, null, null, null, null);
    }

    private StorageSourceSaveRequest s3Req(String name, String type, String basePath, Integer weight, Long quota, String endpoint, String ak, String sk) {
        return new StorageSourceSaveRequest(name, type, basePath, weight, quota, endpoint, "us-east-1", "mcd-bucket", ak, sk, Boolean.TRUE, null, null);
    }

    private StorageSourceSaveRequest davReq(String name, String endpoint, String user, String pass) {
        return new StorageSourceSaveRequest(name, "WEBDAV", "/", 50, null, endpoint, null, null, null, null, null, user, pass);
    }

    private StorageSource buildStoredS3Source(Long id) {
        StorageConfig cfg = StorageConfig.builder()
            .sourceId(id).sourceType(StorageType.S3).basePath("/archive").quotaBytes(1024L)
            .endpoint("http://localhost:9000").region("us-east-1").bucket("mcd-bucket")
            .accessKey("AKIA1234567890").secretKey("origin-secret-key").pathStyleAccess(Boolean.TRUE).build();
        StorageSource entity = new StorageSource();
        entity.setId(id);
        entity.setName("MinIO");
        entity.setSourceType(StorageType.S3);
        entity.setBasePath("/archive");
        entity.setEncryptedConfig(storageConfigCodec.encryptConfig(cfg));
        entity.setTotalBytes(1024L);
        entity.setUsedBytes(0L);
        entity.setPriorityWeight(80);
        entity.setHealthStatus(HealthStatus.ONLINE);
        entity.setLastLatencyMs(35);
        entity.setLastProbedAt(Instant.now());
        return entity;
    }
}
