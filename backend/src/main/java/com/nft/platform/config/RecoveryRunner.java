package com.nft.platform.config;

import com.nft.platform.service.RecoveryService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * 启动任务 2：崩溃恢复。扫描 PROCESSING 订单并按链上 ownerOf 定稿或退款。
 * 链暂时不可达时只记录日志、不阻断应用启动（未决订单保持原状，下次启动继续核对）。
 */
@Component
@Order(10)
public class RecoveryRunner implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(RecoveryRunner.class);

    private final RecoveryService recoveryService;

    public RecoveryRunner(RecoveryService recoveryService) {
        this.recoveryService = recoveryService;
    }

    @Override
    public void run(ApplicationArguments args) {
        try {
            recoveryService.recoverProcessingOrders();
        } catch (Exception e) {
            log.error("启动恢复任务执行异常（未决订单保持 PROCESSING）: {}", e.getMessage(), e);
        }
    }
}
