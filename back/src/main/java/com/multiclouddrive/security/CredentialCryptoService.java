package com.multiclouddrive.security;

/**
 * 存储源敏感凭证加解密服务接口
 */
public interface CredentialCryptoService {

    /**
     * 加密敏感明文字符串并返回带版本前缀的密文
     *
     * @param plaintext 待加密的敏感明文字符串
     * @return 带版本前缀的密文字符串
     * @throws CredentialCryptoException 明文为空、主密钥未配置或加密失败时抛出
     */
    String encrypt(String plaintext);

    /**
     * 解密带版本前缀的密文字符串并校验完整性
     *
     * @param ciphertext 带版本前缀的密文字符串
     * @return 解密后的明文字符串
     * @throws CredentialCryptoException 密文为空、格式非法、完整性校验失败、主密钥未配置或不匹配时抛出
     */
    String decrypt(String ciphertext);

    /**
     * 判断当前是否已配置合法的主密钥
     *
     * @return 已配置合法主密钥返回 {@code true}，否则返回 {@code false}
     */
    boolean isConfigured();
}
