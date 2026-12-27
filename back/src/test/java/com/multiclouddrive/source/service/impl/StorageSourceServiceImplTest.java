package com.multiclouddrive.source.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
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
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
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

    /**
     * 模拟的存储源 Mapper
     */
    @Mock
    private StorageSourceMapper storageSourceMapper;

    /**
     * 模拟的 S3 存储适配器
     */
    @Mock
    private S3StorageAdapter s3StorageAdapter;

    /**
     * 配置编解码与 AES-256-GCM 加密器
     */
    private StorageConfigCodec storageConfigCodec;

    /**
     * 待测试的存储源管理服务实现
     */
    private StorageSourceServiceImpl service;

    /**
     * 初始化 MyBatis-Plus 实体元数据，支持纯 Mockito 单测构建 LambdaWrapper
     */
    @BeforeAll
    static void initMybatisPlusTableInfo() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), StorageSource.class);
    }

    /**
     * 初始化加密组件与服务实例
     */
    @BeforeEach
    void setUp() {
        CryptoProperties props = new CryptoProperties();
        props.setMasterKey(TEST_MASTER_KEY);
        storageConfigCodec = new StorageConfigCodec(new AesGcmCredentialCryptoServiceImpl(props), new ObjectMapper());
        service = new StorageSourceServiceImpl(storageSourceMapper, storageConfigCodec, s3StorageAdapter);
    }

    /**
     * 验证新增 S3 存储源时执行加密落库、保留凭据原始空白并返回脱敏视图
     */
    @Test
    void shouldCreateS3SourceWithEncryptedConfigAndMaskedResponse() {
        when(storageSourceMapper.selectCount(any())).thenReturn(0L);
        stubInsertId(10L);
        StorageSourceSaveRequest req = s3Req(
            "MinIO 归档桶", "s3", "archive/sub", 80, 1024L,
            "http://localhost:9000", "  AKIA1234567890  ", "  s3-secret-key  "
        );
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

    /**
     * 验证新增本地存储源时锚定绝对归一化路径，且不将逻辑配额写入 totalBytes
     */
    @Test
    void shouldCreateLocalSourceWithNormalizedDirectoryPath() {
        when(storageSourceMapper.selectCount(any())).thenReturn(0L);
        stubInsertId(1L);
        StorageSourceSaveRequest req = new StorageSourceSaveRequest(
            "本地测试盘", "LOCAL", "data/sub/../files", null, 4096L,
            null, null, null, null, null, null, null, null
        );
        StorageSourceResponse resp = service.createSource(req);
        assertThat(resp.sourceType()).isEqualTo(StorageType.LOCAL);
        assertThat(resp.basePath()).isEqualTo(Path.of("data/files").toAbsolutePath().normalize().toString());
        assertThat(resp.totalBytes()).isZero();
        assertThat(resp.quotaBytes()).isEqualTo(4096L);
        assertThat(resp.priorityWeight()).isEqualTo(50);
    }

    /**
     * 验证空本地路径、超限权重、内嵌认证端点与重名请求会被正确拦截
     */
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

    /**
     * 验证仅改元数据保留健康状态与凭据，变更连接参数后重置状态并驱逐 S3 缓存
     */
    @Test
    void shouldKeepCredentialsAndStatusOrResetWhenEndpointChanged() {
        StorageSource s3 = buildStoredS3Source(2L);
        when(storageSourceMapper.selectByIdForUpdate(2L)).thenReturn(s3);
        when(storageSourceMapper.selectCount(any())).thenReturn(0L);
        when(storageSourceMapper.update(isNull(), any())).thenReturn(1);

        StorageSourceResponse metaUpdated = service.updateSource(
            2L,
            s3Req("MinIO 新名称", "S3", "/archive", 90, 2048L, "http://localhost:9000", null, "   ")
        );
        assertThat(metaUpdated.healthStatus()).isEqualTo(HealthStatus.ONLINE);
        assertThat(metaUpdated.lastLatencyMs()).isEqualTo(35);
        assertThat(metaUpdated.totalBytes()).isEqualTo(2048L);
        verify(s3StorageAdapter, never()).evictClient(any());

        StorageSourceResponse connUpdated = service.updateSource(
            2L,
            s3Req("MinIO", null, "/new-prefix", 80, null, "http://localhost:19000", null, null)
        );
        assertThat(connUpdated.healthStatus()).isEqualTo(HealthStatus.UNVERIFIED);
        assertThat(connUpdated.lastLatencyMs()).isNull();
        assertThat(connUpdated.lastProbedAt()).isNull();
        assertThat(connUpdated.quotaBytes()).isNull();
        assertThat(connUpdated.totalBytes()).isZero();
        verify(s3StorageAdapter).evictClient(2L);
        verify(storageSourceMapper, times(2)).update(isNull(), any());
    }

    /**
     * 验证禁止原地修改存储源类型以及 WebDAV 同用户名传空串保留原密码策略
     */
    @Test
    void shouldHandleTypeChangeAndWebDavPasswordRetention() {
        when(storageSourceMapper.selectByIdForUpdate(4L)).thenReturn(buildStoredS3Source(4L));
        assertErrorCode(() -> service.updateSource(4L, localReq("s3", "data", 50)), ErrorCode.BAD_REQUEST);

        StorageSource dav = buildStoredWebDavSource(5L, "old-user", "old-pass", 0L, null);
        when(storageSourceMapper.selectByIdForUpdate(5L)).thenReturn(dav);
        when(storageSourceMapper.selectCount(any())).thenReturn(0L);
        when(storageSourceMapper.update(isNull(), any())).thenReturn(1);

        service.updateSource(5L, davReq("WebDAV", "http://localhost:5244/dav", "old-user", ""));
        assertThat(storageConfigCodec.decryptConfig(5L, StorageType.WEBDAV, "/", dav.getEncryptedConfig()).getPassword())
            .isEqualTo("old-pass");
        assertErrorCode(() -> service.updateSource(5L, davReq("WebDAV", "http://localhost:5244/dav", "new-user", null)), ErrorCode.BAD_REQUEST);
    }

    /**
     * 验证启停状态流转、删除前关联保护、删除驱逐 S3 缓存及配置解密读取
     */
    @Test
    void shouldSwitchStatusProtectDeleteAndLoadDecryptedConfig() {
        StorageSource s3 = buildStoredS3Source(6L);
        when(storageSourceMapper.selectById(6L)).thenReturn(s3);
        when(storageSourceMapper.update(isNull(), any())).thenReturn(1);
        when(storageSourceMapper.deleteById(6L)).thenReturn(1);

        assertThat(service.updateEnabledStatus(6L, false).healthStatus()).isEqualTo(HealthStatus.DISABLED);
        assertThat(service.updateEnabledStatus(6L, true).healthStatus()).isEqualTo(HealthStatus.UNVERIFIED);

        when(storageSourceMapper.countFileObjects(6L)).thenReturn(2L);
        assertErrorCode(() -> service.deleteSource(6L), ErrorCode.CONFLICT);
        verify(storageSourceMapper, never()).deleteById(6L);

        when(storageSourceMapper.countFileObjects(6L)).thenReturn(0L);
        service.deleteSource(6L);
        verify(storageSourceMapper).deleteById(6L);
        verify(s3StorageAdapter, times(2)).evictClient(6L);

        assertThat(service.loadDecryptedConfig(6L).getSecretKey()).isEqualTo("origin-secret-key");
        when(storageSourceMapper.selectById(999L)).thenReturn(null);
        assertErrorCode(() -> service.loadDecryptedConfig(999L), ErrorCode.NOT_FOUND);
    }

    /**
     * 验证存在已纳管文件时拦截位置变更，但允许主机/端口/协议迁移及 WebDAV 等效路径尾斜杠
     */
    @Test
    void shouldBlockLocationChangesWhenFilesExistButAllowHostMigration() {
        when(storageSourceMapper.selectCount(any())).thenReturn(0L);
        when(storageSourceMapper.update(isNull(), any())).thenReturn(1);

        StorageSource s3 = buildStoredS3Source(11L);
        when(storageSourceMapper.selectByIdForUpdate(11L)).thenReturn(s3);
        when(storageSourceMapper.countFileObjects(11L)).thenReturn(3L);
        assertErrorCode(
            () -> service.updateSource(11L, s3Req("MinIO", "S3", "/moved", 80, 1024L, "http://localhost:9000", null, null)),
            ErrorCode.CONFLICT
        );
        assertErrorCode(
            () -> service.updateSource(11L, new StorageSourceSaveRequest(
                "MinIO", "S3", "/archive", 80, 1024L, "http://localhost:9000",
                "us-east-1", "other-bucket", null, null, Boolean.TRUE, null, null
            )),
            ErrorCode.CONFLICT
        );
        StorageSourceResponse s3Migrated = service.updateSource(
            11L,
            s3Req("MinIO", "S3", "/archive", 80, 1024L, "https://minio.internal:9443", null, null)
        );
        assertThat(s3Migrated.endpoint()).isEqualTo("https://minio.internal:9443");

        StorageSource dav = buildStoredWebDavSource(12L, "user", "pass", 0L, null);
        when(storageSourceMapper.selectByIdForUpdate(12L)).thenReturn(dav);
        when(storageSourceMapper.countFileObjects(12L)).thenReturn(1L);
        assertErrorCode(
            () -> service.updateSource(12L, davReq("WebDAV", "http://localhost:5244/other", "user", null)),
            ErrorCode.CONFLICT
        );
        assertErrorCode(
            () -> service.updateSource(12L, new StorageSourceSaveRequest(
                "WebDAV", "WEBDAV", "/sub", 50, null, "http://localhost:5244/dav",
                null, null, null, null, null, "user", null
            )),
            ErrorCode.CONFLICT
        );
        StorageSourceResponse davMigrated = service.updateSource(
            12L,
            davReq("WebDAV", "https://dav.internal:8443/dav/", "user", null)
        );
        assertThat(davMigrated.endpoint()).isEqualTo("https://dav.internal:8443/dav/");

        StorageSource local = new StorageSource();
        local.setId(13L);
        local.setName("Local");
        local.setSourceType(StorageType.LOCAL);
        local.setBasePath(Path.of("data/root").toAbsolutePath().normalize().toString());
        local.setTotalBytes(0L);
        local.setUsedBytes(0L);
        local.setPriorityWeight(50);
        local.setHealthStatus(HealthStatus.ONLINE);
        local.setEncryptedConfig(storageConfigCodec.encryptConfig(StorageConfig.builder()
            .sourceId(13L).sourceType(StorageType.LOCAL).basePath(local.getBasePath()).build()));
        when(storageSourceMapper.selectByIdForUpdate(13L)).thenReturn(local);
        when(storageSourceMapper.countFileObjects(13L)).thenReturn(1L);
        assertErrorCode(() -> service.updateSource(13L, localReq("Local", "data/other", 50)), ErrorCode.CONFLICT);
    }

    /**
     * 验证归一化后为空串或包含控制字符的本地路径均被拒绝
     */
    @Test
    void shouldRejectLocalPathsCollapsingToEmptyOrContainingControlChars() {
        assertErrorCode(() -> service.createSource(localReq("dot", ".", 50)), ErrorCode.BAD_REQUEST);
        assertErrorCode(() -> service.createSource(localReq("dot-slash", "./", 50)), ErrorCode.BAD_REQUEST);
        assertErrorCode(() -> service.createSource(localReq("collapse", "sub/..", 50)), ErrorCode.BAD_REQUEST);
        assertErrorCode(() -> service.createSource(localReq("nul", "data\0dir", 50)), ErrorCode.BAD_REQUEST);
        assertErrorCode(() -> service.createSource(localReq("newline", "data\ndir", 50)), ErrorCode.BAD_REQUEST);
        assertErrorCode(() -> service.createSource(localReq("leading-newline", "\ndata/dir", 50)), ErrorCode.BAD_REQUEST);
        assertErrorCode(() -> service.createSource(localReq("trailing-nul", "data/dir\0", 50)), ErrorCode.BAD_REQUEST);
        assertErrorCode(() -> service.createSource(localReq("trailing-crlf", "data/dir\r\n", 50)), ErrorCode.BAD_REQUEST);
    }

    /**
     * 验证纯元数据更新不触碰容量与健康列，且无关联文件时变更物理位置会重置 used_bytes 与探活指标
     */
    @Test
    @SuppressWarnings("unchecked")
    void shouldSkipCapacityAndHealthColumnsOnMetadataOnlyUpdateAndResetUsedBytesOnLocationChange() {
        StorageSource s3 = buildStoredS3Source(70L);
        s3.setUsedBytes(256L);
        when(storageSourceMapper.selectByIdForUpdate(70L)).thenReturn(s3);
        when(storageSourceMapper.selectCount(any())).thenReturn(0L);
        when(storageSourceMapper.countFileObjects(70L)).thenReturn(0L);
        when(storageSourceMapper.update(isNull(), any())).thenReturn(1);

        StorageSourceResponse metaResp = service.updateSource(
            70L,
            s3Req("MinIO 仅改元数据", "S3", "/archive", 95, 1024L, "http://localhost:9000", null, null)
        );
        assertThat(metaResp.usedBytes()).isEqualTo(256L);

        StorageSourceResponse movedResp = service.updateSource(
            70L,
            s3Req("MinIO 迁移位置", "S3", "/moved", 95, 1024L, "http://localhost:9000", null, null)
        );
        assertThat(movedResp.usedBytes()).isZero();
        assertThat(movedResp.healthStatus()).isEqualTo(HealthStatus.UNVERIFIED);

        ArgumentCaptor<LambdaUpdateWrapper<StorageSource>> wrapperCaptor = ArgumentCaptor.forClass(LambdaUpdateWrapper.class);
        verify(storageSourceMapper, times(2)).update(isNull(), wrapperCaptor.capture());
        List<LambdaUpdateWrapper<StorageSource>> wrappers = wrapperCaptor.getAllValues();

        String metaSqlSet = wrappers.get(0).getSqlSet();
        assertThat(metaSqlSet).doesNotContain(
            "total_bytes",
            "used_bytes",
            "health_status",
            "last_latency_ms",
            "last_probed_at"
        );

        String movedSqlSet = wrappers.get(1).getSqlSet();
        assertThat(movedSqlSet).contains(
            "total_bytes",
            "used_bytes",
            "health_status",
            "last_latency_ms",
            "last_probed_at"
        );
    }

    /**
     * 验证端点端口范围、Query/Fragment 与 S3 子路径校验契约
     */
    @Test
    void shouldRejectInvalidEndpointPortQueryFragmentAndS3Path() {
        when(storageSourceMapper.selectCount(any())).thenReturn(0L);
        stubInsertId(20L);

        assertErrorCode(() -> service.createSource(s3Req("s3-path", "S3", "/", 50, null, "http://localhost:9000/prefix", "ak", "sk")), ErrorCode.BAD_REQUEST);
        assertErrorCode(() -> service.createSource(s3Req("s3-query", "S3", "/", 50, null, "http://localhost:9000?a=1", "ak", "sk")), ErrorCode.BAD_REQUEST);
        assertErrorCode(() -> service.createSource(s3Req("s3-frag", "S3", "/", 50, null, "http://localhost:9000#sec", "ak", "sk")), ErrorCode.BAD_REQUEST);
        assertErrorCode(() -> service.createSource(s3Req("s3-port0", "S3", "/", 50, null, "http://localhost:0", "ak", "sk")), ErrorCode.BAD_REQUEST);
        assertErrorCode(() -> service.createSource(s3Req("s3-port-big", "S3", "/", 50, null, "http://localhost:99999", "ak", "sk")), ErrorCode.BAD_REQUEST);

        StorageSourceResponse s3RootSlash = service.createSource(
            s3Req("s3-root", "S3", "/", 50, null, "http://localhost:9000/", "ak", "sk")
        );
        assertThat(s3RootSlash.endpoint()).isEqualTo("http://localhost:9000/");

        assertErrorCode(() -> service.createSource(davReq("dav-query", "http://localhost:5244/dav?a=1", "u", "p")), ErrorCode.BAD_REQUEST);
        assertErrorCode(() -> service.createSource(davReq("dav-frag", "http://localhost:5244/dav#frag", "u", "p")), ErrorCode.BAD_REQUEST);
        assertErrorCode(() -> service.createSource(davReq("dav-port", "http://localhost:99999/dav", "u", "p")), ErrorCode.BAD_REQUEST);
        assertThat(service.createSource(davReq("dav-ok", "http://localhost:5244/dav/sub", "u", "p")).endpoint())
            .isEqualTo("http://localhost:5244/dav/sub");
    }

    /**
     * 验证 DISABLED 源修改连接参数时清理过期探活指标、S3 可清空逻辑配额且 WebDAV 不覆写已探测真实容量
     */
    @Test
    void shouldClearStaleProbeMetricsForDisabledSourceAndAllowClearingQuota() {
        when(storageSourceMapper.selectCount(any())).thenReturn(0L);
        when(storageSourceMapper.update(isNull(), any())).thenReturn(1);

        StorageSource disabledS3 = buildStoredS3Source(30L);
        disabledS3.setHealthStatus(HealthStatus.DISABLED);
        when(storageSourceMapper.selectByIdForUpdate(30L)).thenReturn(disabledS3);

        StorageSourceResponse updatedDisabled = service.updateSource(
            30L,
            s3Req("MinIO", "S3", "/archive", 80, null, "http://localhost:19000", null, null)
        );
        assertThat(updatedDisabled.healthStatus()).isEqualTo(HealthStatus.DISABLED);
        assertThat(updatedDisabled.lastLatencyMs()).isNull();
        assertThat(updatedDisabled.lastProbedAt()).isNull();
        assertThat(updatedDisabled.quotaBytes()).isNull();
        assertThat(updatedDisabled.totalBytes()).isZero();
        verify(s3StorageAdapter).evictClient(30L);

        StorageSource probedDav = buildStoredWebDavSource(
            31L, "user", "pass", 999999L, Instant.now()
        );
        when(storageSourceMapper.selectByIdForUpdate(31L)).thenReturn(probedDav);
        StorageSourceResponse updatedDav = service.updateSource(
            31L,
            new StorageSourceSaveRequest(
                "WebDAV", "WEBDAV", "/", 50, 2048L, "http://localhost:5244/dav",
                null, null, null, null, null, "user", null
            )
        );
        assertThat(updatedDav.quotaBytes()).isEqualTo(2048L);
        assertThat(updatedDav.totalBytes()).isEqualTo(999999L);
    }

    /**
     * 验证并发删除导致受影响 0 行抛 404、ONLINE 态重复启用幂等以及事务提交后再驱逐 S3 缓存
     */
    @Test
    void shouldHandleConcurrentDeleteZeroAffectedRowsIdempotentEnableAndAfterCommitEviction() {
        when(storageSourceMapper.selectCount(any())).thenReturn(0L);

        StorageSource s3 = buildStoredS3Source(40L);
        when(storageSourceMapper.selectById(40L)).thenReturn(s3);
        when(storageSourceMapper.selectByIdForUpdate(40L)).thenReturn(s3);
        when(storageSourceMapper.update(isNull(), any())).thenReturn(0);
        when(storageSourceMapper.countFileObjects(40L)).thenReturn(0L);
        when(storageSourceMapper.deleteById(40L)).thenReturn(0);

        assertErrorCode(
            () -> service.updateSource(40L, s3Req("MinIO", "S3", "/archive", 80, 1024L, "http://localhost:19000", null, null)),
            ErrorCode.NOT_FOUND
        );
        assertErrorCode(() -> service.updateEnabledStatus(40L, false), ErrorCode.NOT_FOUND);
        assertErrorCode(() -> service.deleteSource(40L), ErrorCode.NOT_FOUND);
        verify(s3StorageAdapter, never()).evictClient(40L);

        assertThat(service.updateEnabledStatus(40L, true).healthStatus()).isEqualTo(HealthStatus.ONLINE);
        verify(storageSourceMapper, times(2)).update(isNull(), any());

        when(storageSourceMapper.deleteById(40L)).thenReturn(1);
        TransactionSynchronizationManager.initSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            service.deleteSource(40L);
            verify(s3StorageAdapter, never()).evictClient(40L);
            TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);
            verify(s3StorageAdapter).evictClient(40L);
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
            TransactionSynchronizationManager.setActualTransactionActive(false);
        }
    }

    /**
     * 验证更换 S3 AccessKey 时必须同步提供 SecretKey，且 WebDAV 匿名切换为认证用户名须提供密码
     */
    @Test
    void shouldRequireSecretKeyWhenChangingS3AccessKeyAndHandleWebDavAnonymousSwitch() {
        when(storageSourceMapper.selectCount(any())).thenReturn(0L);
        when(storageSourceMapper.update(isNull(), any())).thenReturn(1);

        StorageSource s3 = buildStoredS3Source(50L);
        when(storageSourceMapper.selectByIdForUpdate(50L)).thenReturn(s3);
        assertErrorCode(
            () -> service.updateSource(50L, s3Req("MinIO", "S3", "/archive", 80, 1024L, "http://localhost:9000", "NEW-AK", null)),
            ErrorCode.BAD_REQUEST
        );
        service.updateSource(50L, s3Req("MinIO", "S3", "/archive", 80, 1024L, "http://localhost:9000", "NEW-AK", "NEW-SK"));
        assertThat(storageConfigCodec.decryptConfig(50L, StorageType.S3, "/archive", s3.getEncryptedConfig()).getSecretKey())
            .isEqualTo("NEW-SK");

        StorageSource anonymousDav = buildStoredWebDavSource(51L, null, null, 0L, null);
        when(storageSourceMapper.selectByIdForUpdate(51L)).thenReturn(anonymousDav);
        assertThatThrownBy(() -> service.updateSource(51L, davReq("WebDAV", "http://localhost:5244/dav", "new-user", null)))
            .isInstanceOf(BusinessException.class)
            .satisfies(ex -> {
                assertThat(((BusinessException) ex).getErrorCode()).isEqualTo(ErrorCode.BAD_REQUEST);
                assertThat(ex.getMessage()).contains("启用 WebDAV 认证用户名时请同时提供对应密码");
            });
    }

    /**
     * 验证仅对唯一约束与外键约束异常转译为 409，其余数据库完整性异常原样向上抛出
     */
    @Test
    void shouldTranslateOnlyUniqueOrForeignKeyDataIntegrityViolations() {
        when(storageSourceMapper.selectCount(any())).thenReturn(0L);
        when(storageSourceMapper.insert(any(StorageSource.class)))
            .thenThrow(new DuplicateKeyException("dup"))
            .thenThrow(new DataIntegrityViolationException("not null", new SQLException("null", "23502")));

        assertErrorCode(() -> service.createSource(localReq("dup-src", "data/a", 50)), ErrorCode.CONFLICT);
        assertThatThrownBy(() -> service.createSource(localReq("null-src", "data/b", 50)))
            .isInstanceOf(DataIntegrityViolationException.class);

        StorageSource s3 = buildStoredS3Source(60L);
        when(storageSourceMapper.selectById(60L)).thenReturn(s3);
        when(storageSourceMapper.countFileObjects(60L)).thenReturn(0L);
        when(storageSourceMapper.deleteById(60L))
            .thenThrow(new DataIntegrityViolationException("fk", new SQLException("fk", "23503")))
            .thenThrow(new DataIntegrityViolationException("other", new SQLException("other", "23514")));

        assertErrorCode(() -> service.deleteSource(60L), ErrorCode.CONFLICT);
        assertThatThrownBy(() -> service.deleteSource(60L))
            .isInstanceOf(DataIntegrityViolationException.class);
    }

    /**
     * 验证预检配置解析始终返回 null sourceId，且正确执行 S3/WebDAV 编辑态凭据复用与错误拦截
     */
    @Test
    void shouldResolveValidatedConfigWithNullSourceIdAndCredentialReuse() {
        StorageConfig createdLocal = service.resolveValidatedConfig(localReq("tmp-local", "data/precheck", 50), null);
        assertThat(createdLocal.getSourceId()).isNull();
        assertThat(createdLocal.getSourceType()).isEqualTo(StorageType.LOCAL);
        assertThat(createdLocal.getBasePath()).isEqualTo(Path.of("data/precheck").toAbsolutePath().normalize().toString());

        StorageSource s3 = buildStoredS3Source(80L);
        when(storageSourceMapper.selectById(80L)).thenReturn(s3);
        StorageConfig s3Reused = service.resolveValidatedConfig(
            s3Req("MinIO", "S3", "/archive", null, 2048L, "http://localhost:9000", null, null),
            80L
        );
        assertThat(s3Reused.getSourceId()).isNull();
        assertThat(s3Reused.getAccessKey()).isEqualTo("AKIA1234567890");
        assertThat(s3Reused.getSecretKey()).isEqualTo("origin-secret-key");
        assertThat(s3Reused.getQuotaBytes()).isEqualTo(2048L);

        assertErrorCode(
            () -> service.resolveValidatedConfig(
                s3Req("MinIO", "S3", "/archive", null, 2048L, "http://localhost:9000", "NEW-AK", null),
                80L
            ),
            ErrorCode.BAD_REQUEST
        );
        assertErrorCode(() -> service.resolveValidatedConfig(localReq("bad", "data", 50), 80L), ErrorCode.BAD_REQUEST);

        StorageSource dav = buildStoredWebDavSource(81L, "dav-user", "dav-pass", 0L, null);
        when(storageSourceMapper.selectById(81L)).thenReturn(dav);
        StorageConfig davReused = service.resolveValidatedConfig(
            davReq("WebDAV", "http://localhost:5244/dav", "dav-user", ""),
            81L
        );
        assertThat(davReused.getSourceId()).isNull();
        assertThat(davReused.getUsername()).isEqualTo("dav-user");
        assertThat(davReused.getPassword()).isEqualTo("dav-pass");

        when(storageSourceMapper.selectById(404L)).thenReturn(null);
        assertErrorCode(() -> service.resolveValidatedConfig(localReq("missing", "data", 50), 404L), ErrorCode.NOT_FOUND);
    }

    private void stubInsertId(Long id) {
        doAnswer(inv -> {
            ((StorageSource) inv.getArgument(0)).setId(id);
            return 1;
        }).when(storageSourceMapper).insert(any(StorageSource.class));
    }

    private void assertErrorCode(org.assertj.core.api.ThrowableAssert.ThrowingCallable call, ErrorCode expected) {
        assertThatThrownBy(call).isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode()).isEqualTo(expected);
    }

    private StorageSourceSaveRequest localReq(String name, String basePath, Integer weight) {
        return new StorageSourceSaveRequest(name, "LOCAL", basePath, weight, null, null, null, null, null, null, null, null, null);
    }

    private StorageSourceSaveRequest s3Req(
        String name, String type, String basePath, Integer weight, Long quota, String endpoint, String ak, String sk) {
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

    private StorageSource buildStoredWebDavSource(
        Long id, String username, String password, long totalBytes, Instant probedAt) {
        StorageSource dav = new StorageSource();
        dav.setId(id);
        dav.setName("WebDAV");
        dav.setSourceType(StorageType.WEBDAV);
        dav.setBasePath("/");
        dav.setPriorityWeight(50);
        dav.setHealthStatus(HealthStatus.ONLINE);
        dav.setTotalBytes(totalBytes);
        dav.setUsedBytes(0L);
        dav.setLastProbedAt(probedAt);
        dav.setEncryptedConfig(storageConfigCodec.encryptConfig(StorageConfig.builder()
            .sourceId(id).sourceType(StorageType.WEBDAV).basePath("/")
            .endpoint("http://localhost:5244/dav").username(username).password(password).build()));
        return dav;
    }
}
