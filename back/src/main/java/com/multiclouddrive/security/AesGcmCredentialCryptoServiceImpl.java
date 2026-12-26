package com.multiclouddrive.security;

import com.multiclouddrive.config.CryptoProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;

/**
 * 基于 AES-256-GCM 的存储源凭证加解密服务实现
 *
 * <p>密文格式：{@code v1:<Base64(12B random IV || ciphertext + 16B GCM tag)>}。
 * 主密钥为空时允许启动并在首次加/解密时拒绝执行；主密钥非空但格式非法时立即启动失败
 */
@Slf4j
@Service
public class AesGcmCredentialCryptoServiceImpl implements CredentialCryptoService {

    /**
     * 密文版本前缀
     */
    private static final String VERSION_PREFIX = "v1:";

    /**
     * 对称加密算法名称
     */
    private static final String AES_ALGORITHM = "AES";

    /**
     * Cipher 转换规格
     */
    private static final String CIPHER_TRANSFORMATION = "AES/GCM/NoPadding";

    /**
     * AES-256 主密钥字节长度
     */
    private static final int MASTER_KEY_BYTES = 32;

    /**
     * GCM 随机初始化向量字节长度
     */
    private static final int GCM_IV_BYTES = 12;

    /**
     * GCM 认证标签位数
     */
    private static final int GCM_TAG_BITS = 128;

    /**
     * GCM 认证标签字节长度
     */
    private static final int GCM_TAG_BYTES = 16;

    /**
     * 合法密文载荷最小字节长度（IV + Auth Tag）
     */
    private static final int MIN_PAYLOAD_BYTES = GCM_IV_BYTES + GCM_TAG_BYTES;

    /**
     * 用于擦除内存敏感字节数组的零字节常量
     */
    private static final byte ZERO_BYTE = 0;

    /**
     * 校验后的 AES-256 主密钥，未配置时为 {@code null}
     */
    private final SecretKey secretKey;

    /**
     * 用于生成 GCM 随机 IV 的安全随机数生成器
     */
    private final SecureRandom secureRandom;

    /**
     * 使用应用加密配置构造 AES-256-GCM 加解密服务实例
     *
     * @param cryptoProperties 凭证加密配置属性
     */
    @Autowired
    public AesGcmCredentialCryptoServiceImpl(CryptoProperties cryptoProperties) {
        this(cryptoProperties, new SecureRandom());
    }

    /**
     * 使用指定配置与安全随机数生成器构造服务实例
     *
     * @param cryptoProperties 凭证加密配置属性
     * @param secureRandom     安全随机数生成器
     */
    AesGcmCredentialCryptoServiceImpl(CryptoProperties cryptoProperties, SecureRandom secureRandom) {
        this.secureRandom = secureRandom;
        this.secretKey = initializeSecretKey(cryptoProperties != null ? cryptoProperties.getMasterKey() : null);
    }

    @Override
    public String encrypt(String plaintext) {
        if (plaintext == null) {
            throw new CredentialCryptoException("待加密凭证不能为空");
        }
        SecretKey key = requireConfiguredKey();

        byte[] iv = new byte[GCM_IV_BYTES];
        secureRandom.nextBytes(iv);
        byte[] plaintextBytes = plaintext.getBytes(StandardCharsets.UTF_8);

        try {
            Cipher cipher = Cipher.getInstance(CIPHER_TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(GCM_TAG_BITS, iv));
            byte[] cipherBytes = cipher.doFinal(plaintextBytes);

            byte[] payload = new byte[iv.length + cipherBytes.length];
            System.arraycopy(iv, 0, payload, 0, iv.length);
            System.arraycopy(cipherBytes, 0, payload, iv.length, cipherBytes.length);

            return VERSION_PREFIX + Base64.getEncoder().encodeToString(payload);
        } catch (GeneralSecurityException e) {
            throw new CredentialCryptoException("凭证加密失败", e);
        } finally {
            Arrays.fill(plaintextBytes, ZERO_BYTE);
        }
    }

    @Override
    public String decrypt(String ciphertext) {
        if (ciphertext == null || ciphertext.isBlank()) {
            throw new CredentialCryptoException("待解密凭证密文不能为空");
        }
        SecretKey key = requireConfiguredKey();

        if (!ciphertext.startsWith(VERSION_PREFIX)) {
            throw new CredentialCryptoException("凭证密文格式非法：缺少受支持的版本前缀");
        }

        String encodedPayload = ciphertext.substring(VERSION_PREFIX.length());
        byte[] payload;
        try {
            payload = Base64.getDecoder().decode(encodedPayload);
        } catch (IllegalArgumentException e) {
            throw new CredentialCryptoException("凭证密文格式非法：Base64 解码失败", e);
        }

        if (payload.length < MIN_PAYLOAD_BYTES) {
            throw new CredentialCryptoException("凭证密文格式非法：载荷长度不足");
        }

        byte[] iv = Arrays.copyOfRange(payload, 0, GCM_IV_BYTES);
        byte[] cipherBytes = Arrays.copyOfRange(payload, GCM_IV_BYTES, payload.length);

        byte[] plaintextBytes = null;
        try {
            Cipher cipher = Cipher.getInstance(CIPHER_TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(GCM_TAG_BITS, iv));
            plaintextBytes = cipher.doFinal(cipherBytes);
            return new String(plaintextBytes, StandardCharsets.UTF_8);
        } catch (GeneralSecurityException e) {
            throw new CredentialCryptoException("凭证解密失败：密文已损坏、被篡改或主密钥不匹配", e);
        } finally {
            if (plaintextBytes != null) {
                Arrays.fill(plaintextBytes, ZERO_BYTE);
            }
        }
    }

    @Override
    public boolean isConfigured() {
        return secretKey != null;
    }

    private SecretKey requireConfiguredKey() {
        if (secretKey == null) {
            throw new CredentialCryptoException("凭证加密主密钥未配置，请设置环境变量 MCD_CRYPTO_MASTER_KEY");
        }
        return secretKey;
    }

    private SecretKey initializeSecretKey(String rawMasterKey) {
        if (rawMasterKey == null || rawMasterKey.isBlank()) {
            log.warn("未配置凭证加密主密钥 mcd.crypto.master-key（环境变量 MCD_CRYPTO_MASTER_KEY），加解密操作将在调用时被拒绝");
            return null;
        }

        String trimmed = rawMasterKey.trim();
        byte[] keyBytes;
        try {
            keyBytes = Base64.getDecoder().decode(trimmed);
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("凭证加密主密钥 mcd.crypto.master-key 不是合法的 Base64 编码", e);
        }

        if (keyBytes.length != MASTER_KEY_BYTES) {
            int actualLength = keyBytes.length;
            Arrays.fill(keyBytes, ZERO_BYTE);
            throw new IllegalStateException(
                    "凭证加密主密钥 mcd.crypto.master-key 解码长度必须为 " + MASTER_KEY_BYTES
                            + " 字节（AES-256），当前为 " + actualLength + " 字节"
            );
        }

        try {
            return new SecretKeySpec(keyBytes, AES_ALGORITHM);
        } finally {
            Arrays.fill(keyBytes, ZERO_BYTE);
        }
    }
}
