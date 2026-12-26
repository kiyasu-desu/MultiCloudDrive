package com.multiclouddrive.storage;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.multiclouddrive.common.api.ErrorCode;
import com.multiclouddrive.config.CryptoProperties;
import com.multiclouddrive.security.AesGcmCredentialCryptoServiceImpl;
import com.multiclouddrive.security.CredentialCryptoException;
import com.multiclouddrive.security.CredentialCryptoService;
import com.multiclouddrive.storage.exception.StorageException;
import com.multiclouddrive.storage.model.StorageConfig;
import com.multiclouddrive.storage.model.StorageType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@link StorageConfigCodec} 与 {@link StorageConfig} 脱敏行为单元测试
 */
class StorageConfigCodecTest {

    /**
     * 仅测试使用的固定 32 字节 Base64 密钥（ASCII "0123456789abcdef" 重复两次）
     */
    private static final String TEST_MASTER_KEY = "MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=";

    /**
     * 密文版本前缀
     */
    private static final String VERSION_PREFIX = "v1:";

    /**
     * 脱敏占位字符串
     */
    private static final String MASKED_SECRET = "******";

    /**
     * 加解密服务实例
     */
    private CredentialCryptoService cryptoService;

    /**
     * 被测配置编解码器
     */
    private StorageConfigCodec codec;

    /**
     * 初始化测试依赖
     */
    @BeforeEach
    void setUp() {
        CryptoProperties properties = new CryptoProperties();
        properties.setMasterKey(TEST_MASTER_KEY);
        cryptoService = new AesGcmCredentialCryptoServiceImpl(properties);
        codec = new StorageConfigCodec(cryptoService, new ObjectMapper());
    }

    /**
     * 验证 S3 配置加密与解密往返一致且密文不含明文凭据
     */
    @Test
    void shouldEncryptAndDecryptS3ConfigRoundTrip() {
        StorageConfig original = StorageConfig.builder()
                .sourceId(101L)
                .sourceType(StorageType.S3)
                .basePath("/archive")
                .quotaBytes(10_737_418_240L)
                .endpoint("http://localhost:9000")
                .region("us-east-1")
                .bucket("mcd-bucket")
                .accessKey("AKIA1234567890")
                .secretKey("s3-super-secret-key")
                .pathStyleAccess(Boolean.TRUE)
                .build();

        String encrypted = codec.encryptConfig(original);

        assertThat(encrypted)
                .startsWith(VERSION_PREFIX)
                .doesNotContain("AKIA1234567890")
                .doesNotContain("s3-super-secret-key");

        StorageConfig restored = codec.decryptConfig(101L, StorageType.S3, "/archive", encrypted);
        assertThat(restored).isEqualTo(original);
    }

    /**
     * 验证 WebDAV 配置加密与解密往返一致且密文不含明文密码
     */
    @Test
    void shouldEncryptAndDecryptWebDavConfigRoundTrip() {
        StorageConfig original = StorageConfig.builder()
                .sourceId(202L)
                .sourceType(StorageType.WEBDAV)
                .basePath("/dav/测试目录")
                .quotaBytes(5_368_709_120L)
                .endpoint("http://localhost:5244/dav")
                .username("demo-user")
                .password("dav-pass-!@#")
                .build();

        String encrypted = codec.encryptConfig(original);

        assertThat(encrypted)
                .startsWith(VERSION_PREFIX)
                .doesNotContain("dav-pass-!@#");

        StorageConfig restored = codec.decryptConfig(202L, StorageType.WEBDAV, "/dav/测试目录", encrypted);
        assertThat(restored).isEqualTo(original);
    }

    /**
     * 验证 StorageConfig 的 toString 与 maskedCopy 均不泄露密钥与密码
     */
    @Test
    void shouldMaskSensitiveFieldsInToStringAndMaskedCopy() {
        StorageConfig config = StorageConfig.builder()
                .sourceId(1L)
                .sourceType(StorageType.S3)
                .endpoint("http://localhost:9000")
                .accessKey("AKIA1234567890")
                .secretKey("super-secret-value")
                .password("plain-password")
                .build();

        StorageConfig masked = codec.maskSensitiveFields(config);
        String text = config.toString();

        assertThat(masked.getAccessKey()).isEqualTo("AK****90");
        assertThat(masked.getSecretKey()).isEqualTo(MASKED_SECRET);
        assertThat(masked.getPassword()).isEqualTo(MASKED_SECRET);
        assertThat(text)
                .contains("AK****90")
                .contains(MASKED_SECRET)
                .doesNotContain("AKIA1234567890")
                .doesNotContain("super-secret-value")
                .doesNotContain("plain-password");

        StorageConfig shortKeyConfig = config.toBuilder().accessKey("short").build();
        assertThat(codec.maskSensitiveFields(shortKeyConfig).getAccessKey()).isEqualTo(MASKED_SECRET);
    }

    /**
     * 验证 endpoint 中内嵌的 URI 认证信息在 maskedCopy 与 toString 中均被脱敏且不影响路径中的 @ 字符
     */
    @Test
    void shouldRedactEmbeddedCredentialsInEndpointForMaskedCopyAndToString() {
        StorageConfig embedded = StorageConfig.builder()
                .sourceId(2L)
                .sourceType(StorageType.WEBDAV)
                .endpoint("https://dav-user:embed-secret@example.com:5244/dav/path")
                .build();
        StorageConfig maskedEmbedded = embedded.maskedCopy();
        assertThat(maskedEmbedded.getEndpoint()).isEqualTo("https://******@example.com:5244/dav/path");
        assertThat(embedded.toString())
                .contains("https://******@example.com:5244/dav/path")
                .doesNotContain("embed-secret")
                .doesNotContain("dav-user");

        StorageConfig nonStandard = embedded.toBuilder()
                .endpoint("https://u:p@ss word@example.com/dav/@public")
                .build();
        assertThat(nonStandard.maskedCopy().getEndpoint()).isEqualTo("https://******@example.com/dav/@public");
        assertThat(nonStandard.toString())
                .contains("https://******@example.com/dav/@public")
                .doesNotContain("p@ss word");

        StorageConfig pathAtOnly = embedded.toBuilder()
                .endpoint("https://example.com/dav/@me/file")
                .build();
        assertThat(pathAtOnly.maskedCopy().getEndpoint()).isEqualTo("https://example.com/dav/@me/file");
    }

    /**
     * 验证加密空配置、解密空白密文或非法 JSON 密文均抛出预期异常且不泄露原文
     */
    @Test
    void shouldRejectNullConfigBlankCiphertextAndInvalidJsonPayload() {
        assertThatThrownBy(() -> codec.encryptConfig(null))
                .isInstanceOf(StorageException.class)
                .extracting(ex -> ((StorageException) ex).getErrorCode())
                .isEqualTo(ErrorCode.BAD_REQUEST);

        assertThatThrownBy(() -> codec.decryptConfig(1L, StorageType.LOCAL, "/", "   "))
                .isInstanceOf(StorageException.class)
                .extracting(ex -> ((StorageException) ex).getErrorCode())
                .isEqualTo(ErrorCode.BAD_REQUEST);

        assertThatThrownBy(() -> codec.decryptConfig(1L, StorageType.LOCAL, "/", "invalid-cipher"))
                .isInstanceOf(CredentialCryptoException.class);

        String invalidJsonCipher = cryptoService.encrypt("{not-json-secret-value");
        assertThatThrownBy(() -> codec.decryptConfig(1L, StorageType.S3, "/", invalidJsonCipher))
                .isInstanceOf(StorageException.class)
                .satisfies(ex -> {
                    assertThat(((StorageException) ex).getErrorCode()).isEqualTo(ErrorCode.BAD_REQUEST);
                    assertThat(ex.getMessage()).doesNotContain("not-json-secret-value");
                });
    }
}
