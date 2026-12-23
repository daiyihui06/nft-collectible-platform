package com.nft.platform.security;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/** 托管钱包生成器单元测试（纯内存）：secp256k1 密钥格式、地址格式、随机不重复。 */
class WalletGeneratorTest {

    private final WalletGenerator generator = new WalletGenerator();

    @Test
    @DisplayName("生成的地址为 0x + 40 位小写十六进制，私钥为 64 位小写十六进制且在曲线阶范围内")
    void walletFormat() {
        WalletGenerator.Wallet wallet = generator.generate();
        assertThat(wallet.address()).matches("^0x[0-9a-f]{40}$");
        assertThat(wallet.privateKeyHex()).matches("^[0-9a-f]{64}$");
        // secp256k1 私钥必须落在 [1, n-1]，十六进制长度 64 且不全为 0
        assertThat(wallet.privateKeyHex()).isNotEqualTo("0".repeat(64));
        assertThat(wallet.privateKeyHex().compareTo("FFFFFFFFFFFFFFFFFFFFFFFEBAAEDCE6AF48A03BBFD25E8CD0364141".toLowerCase()))
                .isLessThan(0);
    }

    @Test
    @DisplayName("批量生成 50 个钱包：地址与私钥均不重复")
    void walletsAreUnique() {
        Set<String> addresses = new HashSet<>();
        Set<String> privateKeys = new HashSet<>();
        for (int i = 0; i < 50; i++) {
            WalletGenerator.Wallet wallet = generator.generate();
            assertThat(addresses.add(wallet.address())).isTrue();
            assertThat(privateKeys.add(wallet.privateKeyHex())).isTrue();
        }
    }
}
