package com.multiclouddrive.storage;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.multiclouddrive.security.CredentialCryptoService;
import com.multiclouddrive.storage.exception.StorageException;
import com.multiclouddrive.storage.model.StorageConfig;
import com.multiclouddrive.storage.model.StorageType;
import org.springframework.stereotype.Component;

/**
 * 存储源敏感配置 JSON 序列化与 AES-256-GCM 密文编解码器
 */
@Component
public class StorageConfigCodec {

    /**
     * 凭证加解密服务
     */
    private final CredentialCryptoService credentialCryptoService;

    /**
     * JSON 序列化与反序列化工具
     */
    private final ObjectMapper objectMapper;

    /**
     * 构造存储源配置编解码器
     *
     * @param credentialCryptoService 凭证加解密服务
     * @param objectMapper            JSON 映射器
     */
    public StorageConfigCodec(CredentialCryptoService credentialCryptoService, ObjectMapper objectMapper) {
        this.credentialCryptoService = credentialCryptoService;
        this.objectMapper = objectMapper;
    }

    /**
     * 将存储源配置中的端点与认证凭据序列化并加密为落库密文
     *
     * @param config 运行时存储源配置
     * @return 带版本前缀的 AES-256-GCM 密文字符串
     * @throws StorageException 配置为空或序列化失败时抛出
     */
    public String encryptConfig(StorageConfig config) {
        if (config == null) {
            throw StorageException.badRequest("存储源配置不能为空");
        }
        EncryptedConfigPayload payload = new EncryptedConfigPayload(
            config.getEndpoint(),
            config.getRegion(),
            config.getBucket(),
            config.getAccessKey(),
            config.getSecretKey(),
            config.getPathStyleAccess(),
            config.getUsername(),
            config.getPassword(),
            config.getQuotaBytes()
        );
        String json;
        try {
            json = objectMapper.writeValueAsString(payload);
        } catch (JsonProcessingException e) {
            throw StorageException.badRequest("存储源配置序列化失败");
        }
        return credentialCryptoService.encrypt(json);
    }

    /**
     * 解密落库密文并组装完整的运行时 {@link StorageConfig}
     *
     * @param sourceId        存储源数据库主键 ID
     * @param sourceType      存储源类型
     * @param basePath        存储源基准路径或前缀
     * @param encryptedConfig 数据库保存的密文配置
     * @return 解密还原后的运行时配置对象
     * @throws StorageException 类型或密文为空、或 JSON 反序列化失败时抛出
     */
    public StorageConfig decryptConfig(Long sourceId, StorageType sourceType, String basePath, String encryptedConfig) {
        if (sourceType == null) {
            throw StorageException.badRequest("存储源类型不能为空");
        }
        if (encryptedConfig == null || encryptedConfig.isBlank()) {
            throw StorageException.badRequest("存储源密文配置不能为空");
        }
        String json = credentialCryptoService.decrypt(encryptedConfig);
        EncryptedConfigPayload payload;
        try {
            payload = objectMapper.readValue(json, EncryptedConfigPayload.class);
        } catch (JsonProcessingException e) {
            throw StorageException.badRequest("存储源配置反序列化失败");
        }
        return StorageConfig.builder()
            .sourceId(sourceId)
            .sourceType(sourceType)
            .basePath(basePath)
            .quotaBytes(payload.quotaBytes())
            .endpoint(payload.endpoint())
            .region(payload.region())
            .bucket(payload.bucket())
            .accessKey(payload.accessKey())
            .secretKey(payload.secretKey())
            .pathStyleAccess(payload.pathStyleAccess())
            .username(payload.username())
            .password(payload.password())
            .build();
    }

    /**
     * 返回敏感凭据已脱敏的配置副本
     *
     * @param config 原始存储源配置
     * @return 脱敏后的配置副本，入参为 {@code null} 时返回 {@code null}
     */
    public StorageConfig maskSensitiveFields(StorageConfig config) {
        return config == null ? null : config.maskedCopy();
    }

    /**
     * 落库加密 JSON 载荷模型，仅承载连接参数、凭据与可选配额
     *
     * @param endpoint        服务端点 URL
     * @param region          区域标识
     * @param bucket          桶名称
     * @param accessKey       访问键
     * @param secretKey       访问密钥
     * @param pathStyleAccess 是否启用 Path-Style 访问
     * @param username        WebDAV 用户名
     * @param password        WebDAV 密码
     * @param quotaBytes      可选逻辑配额上限（字节）
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonIgnoreProperties(ignoreUnknown = true)
    private record EncryptedConfigPayload(
        String endpoint,
        String region,
        String bucket,
        String accessKey,
        String secretKey,
        Boolean pathStyleAccess,
        String username,
        String password,
        Long quotaBytes
    ) {
    }
}
