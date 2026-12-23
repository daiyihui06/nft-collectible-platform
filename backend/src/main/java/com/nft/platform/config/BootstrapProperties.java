package com.nft.platform.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** 系统预置账号配置（app.bootstrap.*）：管理员 admin 与平台托管账号 platform。 */
@Getter
@Setter
@ConfigurationProperties(prefix = "app.bootstrap")
public class BootstrapProperties {
    private String adminUsername = "admin";
    private String adminPassword;
    private String adminNickname = "管理员";
    private String platformUsername = "platform";
    private String platformPassword;
    private String platformNickname = "平台托管账号";
}
