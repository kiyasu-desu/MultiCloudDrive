package com.multiclouddrive.security;

import com.multiclouddrive.config.CryptoProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@link AesGcmCredentialCryptoServiceImpl} 单元测试
 */
class AesGcmCredentialCryptoServiceImplTest {

    /**
     * 仅测试使用的固定 32 字节 Base64 密钥（ASCII "0123456789abcdef" 重复两次）
     */
    private static final String TEST_KEY_A = "MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=";

    /**
     * 仅测试使用的第二把 32 字节 Base64 密钥（ASCII "fedcba9876543210" 重复两次）
     */
    private static final String TEST_KEY_B = "ZmVkY2JhOTg3NjU0MzIxMGZlZGNiYTk4NzY1NDMyMTA=";

    /**
     * 密文版本前缀
     */
    private static final String VERSION_PREFIX = "v1:";

    /**
     * GCM 随机初始化向量字节长度
     */
    private static final int GCM_IV_BYTES = 12;

    /**
     * 合法密文载荷最小字节长度（12 字节 IV + 16 字节 Auth Tag）
     */
    private static final int MIN_PAYLOAD_BYTES = 28;

    /**
     * 篡改测试使用的单比特翻转掩码
     */
    private static final byte TAMPER_BIT_MASK = 0x01;

    private static AesGcmCredentialCryptoServiceImpl serviceWithKey(String base64Key) {
        CryptoProperties properties = new CryptoProperties();
        properties.setMasterKey(base64Key);
        return new AesGcmCredentialCryptoServiceImpl(properties);
    }

    /**
     * 验证包含 Unicode 与 JSON 的凭据内容可正常加密并解密还原
     */
    @Test
    void shouldEncryptAndDecryptRoundTripWithUnicodeAndJson() {
        CredentialCryptoService service = serviceWithKey(TEST_KEY_A);
        String plaintext = "{\"endpoint\":\"http://localhost:9000\",\"bucket\":\"测试桶\",\"secretKey\":\"s3cr3t-value-123\"}";

        String ciphertext = service.encrypt(plaintext);

        assertThat(service.isConfigured()).isTrue();
        assertThat(ciphertext)
                .startsWith(VERSION_PREFIX)
                .doesNotContain("s3cr3t-value-123")
                .doesNotContain("测试桶");
        assertThat(service.decrypt(ciphertext)).isEqualTo(plaintext);
    }

    /**
     * 测试空字符串的加密与解密，验证密文包含版本前缀且解密结果为空字符串
     */
    @Test
    void shouldEncryptAndDecryptEmptyString() {
        CredentialCryptoService service = serviceWithKey(TEST_KEY_A);

        String ciphertext = service.encrypt("");

        assertThat(ciphertext).startsWith(VERSION_PREFIX);
        assertThat(service.decrypt(ciphertext)).isEmpty();
    }

    /**
     * 验证相同明文多次加密会生成不同密文，且密文均可正确解密为原明文
     */
    @Test
    void shouldProduceDifferentCiphertextsForSamePlaintext() {
        CredentialCryptoService service = serviceWithKey(TEST_KEY_A);
        String plaintext = "{\"password\":\"demo-pass\"}";

        String first = service.encrypt(plaintext);
        String second = service.encrypt(plaintext);

        assertThat(first).isNotEqualTo(second);
        assertThat(service.decrypt(first)).isEqualTo(plaintext);
        assertThat(service.decrypt(second)).isEqualTo(plaintext);
    }

    /**
     * 验证篡改密文主体或认证标签后，解密操作会被拒绝。
     * <p>
     * 当密文主体或认证标签被篡改时，{@code decrypt} 应抛出 {@link CredentialCryptoException}，
     * 且异常消息不得包含明文、被篡改密文或测试密钥。
     */
    @Test
    void shouldRejectTamperedCiphertext() {
        CredentialCryptoService service = serviceWithKey(TEST_KEY_A);
        String plaintext = "sensitive-token-value";
        String ciphertext = service.encrypt(plaintext);
        byte[] raw = Base64.getDecoder().decode(ciphertext.substring(VERSION_PREFIX.length()));

        byte[] tamperedBody = raw.clone();
        tamperedBody[GCM_IV_BYTES] ^= TAMPER_BIT_MASK;
        String tamperedBodyCipher = VERSION_PREFIX + Base64.getEncoder().encodeToString(tamperedBody);

        assertThatThrownBy(() -> service.decrypt(tamperedBodyCipher))
                .isInstanceOf(CredentialCryptoException.class)
                .satisfies(ex -> assertThat(ex.getMessage())
                        .doesNotContain(plaintext)
                        .doesNotContain(tamperedBodyCipher)
                        .doesNotContain(TEST_KEY_A));

        byte[] tamperedTag = raw.clone();
        tamperedTag[tamperedTag.length - 1] ^= TAMPER_BIT_MASK;
        String tamperedTagCipher = VERSION_PREFIX + Base64.getEncoder().encodeToString(tamperedTag);

        assertThatThrownBy(() -> service.decrypt(tamperedTagCipher))
                .isInstanceOf(CredentialCryptoException.class)
                .satisfies(ex -> assertThat(ex.getMessage())
                        .doesNotContain(plaintext)
                        .doesNotContain(tamperedTagCipher)
                        .doesNotContain(TEST_KEY_A));
    }

    /**
     * 验证使用不同主密钥进行解密时应抛出 {@link CredentialCryptoException}，
     * 且异常消息不得泄露明文、密文以及任一主密钥信息
     */
    @Test
    void shouldRejectDecryptionWithDifferentMasterKey() {
        CredentialCryptoService serviceA = serviceWithKey(TEST_KEY_A);
        CredentialCryptoService serviceB = serviceWithKey(TEST_KEY_B);
        String plaintext = "cross-key-secret";
        String ciphertext = serviceA.encrypt(plaintext);

        assertThatThrownBy(() -> serviceB.decrypt(ciphertext))
                .isInstanceOf(CredentialCryptoException.class)
                .satisfies(ex -> assertThat(ex.getMessage())
                        .doesNotContain(plaintext)
                        .doesNotContain(ciphertext)
                        .doesNotContain(TEST_KEY_A)
                        .doesNotContain(TEST_KEY_B));
    }

    /**
     * 验证解密方法会拒绝格式错误的密文，并抛出 {@link CredentialCryptoException} 异常
     *
     * @param invalidCiphertext 无效的密文字符串，包括空白、缺失版本前缀、版本格式错误及非法 Base64 等情况
     */
    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {
            "   ",
            "missing-version-prefix",
            "v2:AAAA",
            "v1:not-valid-base64!!!",
            "v1:MDEyMzQ1Njc4OWFiY2RlZg=="
    })
    void shouldRejectMalformedCiphertext(String invalidCiphertext) {
        CredentialCryptoService service = serviceWithKey(TEST_KEY_A);

        assertThatThrownBy(() -> service.decrypt(invalidCiphertext))
                .isInstanceOf(CredentialCryptoException.class);
    }

    /**
     * 测试加密时传入null明文应抛出 {@link CredentialCryptoException}
     */
    @Test
    void shouldRejectNullPlaintextOnEncrypt() {
        CredentialCryptoService service = serviceWithKey(TEST_KEY_A);

        assertThatThrownBy(() -> service.encrypt(null))
                .isInstanceOf(CredentialCryptoException.class);
    }

    /**
     * 验证主密钥为空白时允许构造服务，但在加密或解密时抛出 {@link CredentialCryptoException}
     *
     * @param blankKey 空白主密钥
     */
    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"   ", "\t\n"})
    void shouldAllowConstructionWhenMasterKeyBlankButFailOnUse(String blankKey) {
        CredentialCryptoService service = serviceWithKey(blankKey);

        assertThat(service.isConfigured()).isFalse();
        assertThatThrownBy(() -> service.encrypt("hello"))
                .isInstanceOf(CredentialCryptoException.class);
        assertThatThrownBy(() -> service.decrypt(
                VERSION_PREFIX + Base64.getEncoder().encodeToString(new byte[MIN_PAYLOAD_BYTES])))
                .isInstanceOf(CredentialCryptoException.class);
    }

    /**
     * 测试主密钥为非法 Base64 或长度错误时是否快速失败
     * <p>
     * 非法 Base64 或长度不足的密钥应抛出 {@link IllegalStateException}，
     * 且异常信息不应包含原始密钥；长度不足时异常信息应包含期望长度 32 与实际长度 16
     */
    @Test
    void shouldFailFastWhenMasterKeyIsInvalidBase64OrWrongLength() {
        String invalidBase64 = "not-base64-key!@#";
        assertThatThrownBy(() -> serviceWithKey(invalidBase64))
                .isInstanceOf(IllegalStateException.class)
                .satisfies(ex -> assertThat(ex.getMessage()).doesNotContain(invalidBase64));

        String shortKey = Base64.getEncoder().encodeToString("0123456789abcdef".getBytes(StandardCharsets.UTF_8));
        assertThatThrownBy(() -> serviceWithKey(shortKey))
                .isInstanceOf(IllegalStateException.class)
                .satisfies(ex -> assertThat(ex.getMessage())
                        .contains("32")
                        .contains("16")
                        .doesNotContain(shortKey));
    }

    /**
     * 测试主密钥前后包含空白字符时仍可被接受，并能正常完成加解密
     */
    @Test
    void shouldAcceptMasterKeyWithSurroundingWhitespace() {
        CredentialCryptoService service = serviceWithKey("  " + TEST_KEY_A + "\r\n");

        assertThat(service.isConfigured()).isTrue();
        String ciphertext = service.encrypt("trimmed-ok");
        assertThat(service.decrypt(ciphertext)).isEqualTo("trimmed-ok");
    }
}
