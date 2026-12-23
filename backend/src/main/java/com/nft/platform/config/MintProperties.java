package com.nft.platform.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** 铸造参数限制（app.mint.*）：图片大小上限等。 */
@Getter
@Setter
@ConfigurationProperties(prefix = "app.mint")
public class MintProperties {
    /** 单张图片允许的最大字节数，默认 5MB */
    private long maxImageBytes = 5 * 1024 * 1024L;
}
