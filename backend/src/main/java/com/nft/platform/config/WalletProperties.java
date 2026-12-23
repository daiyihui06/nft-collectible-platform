package com.nft.platform.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** 托管钱包私钥加密配置（app.wallet.*）。masterKey 为 Base64 编码的 32 字节 AES-256 主密钥。 */
@Getter
@Setter
@ConfigurationProperties(prefix = "app.wallet")
public class WalletProperties {
    private String masterKey;
}
