package com.nft.platform.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** JWT 配置（app.jwt.*）。密钥从环境变量 JWT_SECRET 注入，不允许硬编码。 */
@Getter
@Setter
@ConfigurationProperties(prefix = "app.jwt")
public class JwtProperties {
    private String secret;
    private long expireMinutes = 720;
}
