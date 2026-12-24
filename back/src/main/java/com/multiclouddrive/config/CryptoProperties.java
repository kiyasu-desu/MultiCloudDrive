package com.multiclouddrive.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 存储源凭证加解密配置属性，由环境变量 {@code MCD_CRYPTO_MASTER_KEY} 注入
 */
@Data
@ConfigurationProperties(prefix = "mcd.crypto")
public class CryptoProperties {

    /**
     * 32 字节 Base64 编码的 AES-256-GCM 主密钥。
     */
    private String masterKey;
}
