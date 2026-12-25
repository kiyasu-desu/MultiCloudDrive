package com.multiclouddrive.security;

import java.io.Serial;

/**
 * 存储源凭证加解密异常
 * <br>
 * 异常消息严禁包含明文、密文或主密钥内容
 */
public class CredentialCryptoException extends RuntimeException {

    /**
     * 序列化版本号
     */
    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * 使用脱敏错误消息构造凭证加解密异常
     *
     * @param message 错误描述
     */
    public CredentialCryptoException(String message) {
        super(message);
    }

    /**
     * 使用脱敏错误消息与根因异常构造凭证加解密异常
     *
     * @param message 错误描述
     * @param cause   根因异常
     */
    public CredentialCryptoException(String message, Throwable cause) {
        super(message, cause);
    }
}
