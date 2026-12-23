package com.nft.platform;

import com.nft.platform.config.BootstrapProperties;
import com.nft.platform.config.ChainProperties;
import com.nft.platform.config.IpfsProperties;
import com.nft.platform.config.JwtProperties;
import com.nft.platform.config.MintProperties;
import com.nft.platform.config.WalletProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

/**
 * NFT 数字藏品平台后端启动类。
 *
 * <p>分层：controller / service / repository / chain / ipfs / security / dto / entity。
 * 调用链上合约只允许经过 {@code com.nft.platform.chain.ChainService}。</p>
 */
@SpringBootApplication
@EnableConfigurationProperties({
        JwtProperties.class,
        WalletProperties.class,
        BootstrapProperties.class,
        ChainProperties.class,
        IpfsProperties.class,
        MintProperties.class
})
public class NftPlatformApplication {

    public static void main(String[] args) {
        SpringApplication.run(NftPlatformApplication.class, args);
    }
}
