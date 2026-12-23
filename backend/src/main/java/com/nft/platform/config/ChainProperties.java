package com.nft.platform.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** FISCO BCOS 链配置（app.chain.*）：SDK toml 路径、群组 ID、合约地址，全部来自环境变量。 */
@Getter
@Setter
@ConfigurationProperties(prefix = "app.chain")
public class ChainProperties {
    private String configFile;
    private String groupId = "group0";
    private String contractAddress;
}
