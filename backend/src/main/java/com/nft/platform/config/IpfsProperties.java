package com.nft.platform.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** Kubo IPFS HTTP API 配置（app.ipfs.*）。 */
@Getter
@Setter
@ConfigurationProperties(prefix = "app.ipfs")
public class IpfsProperties {
    private String apiUrl = "http://127.0.0.1:5001";
    private long connectTimeoutSeconds = 5;
    private long requestTimeoutSeconds = 30;
}
