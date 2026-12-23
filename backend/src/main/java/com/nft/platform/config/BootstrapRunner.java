package com.nft.platform.config;

import com.nft.platform.service.BootstrapService;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * 启动任务 1：初始化系统预置账号（admin、platform），幂等。
 * 缺少必要的环境变量（密码、JWT 密钥、钱包主密钥）时启动直接失败，避免带着默认弱口令运行。
 */
@Component
@Order(0)
public class BootstrapRunner implements ApplicationRunner {

    private final BootstrapService bootstrapService;

    public BootstrapRunner(BootstrapService bootstrapService) {
        this.bootstrapService = bootstrapService;
    }

    @Override
    public void run(ApplicationArguments args) {
        bootstrapService.ensurePresetAccounts();
    }
}
