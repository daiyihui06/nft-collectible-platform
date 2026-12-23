package com.nft.platform.security;

import com.nft.platform.config.WalletProperties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Base64;
import java.util.HashSet;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 托管钱包私钥加密单元测试（纯内存）：AES-256-GCM、随机 IV、密文不含明文、篡改可检测、主密钥缺失启动失败。
 */
class PrivateKeyCipherTest {

    private static final String MASTER_KEY_A = Base64.getEncoder()
            .encodeToString("0123456789abcdef0123456789abcdef".getBytes());
    private static final String MASTER_KEY_B = Base64.getEncoder()
            .encodeToString("fedcba9876543210fedcba9876543210".getBytes());

    private static PrivateKeyCipher cipher(String masterKey) {
        WalletProperties properties = new WalletProperties();
        properties.setMasterKey(masterKey);
        return new PrivateKeyCipher(properties);
    }

    @Test
    @DisplayName("加密后再解密能还原明文，落库格式为 v1:Base64(IV):Base64(密文||Tag)")
    void encryptThenDecryptRoundTrip() {
        PrivateKeyCipher cipher = cipher(MASTER_KEY_A);
        String privateKey = "4c0883a69102937d6231471b5dbb6204fe5129617082792ae468d01a3f362318";
        String stored = cipher.encrypt(privateKey);

        assertThat(stored).startsWith("v1:").hasSizeGreaterThan(40);
        assertThat(stored.split(":")).hasSize(3);
        assertThat(stored).doesNotContain(privateKey);
        assertThat(stored).doesNotContain("4c0883a6");
        assertThat(PrivateKeyCipher.extractIv(stored)).hasSize(12);
        // GCM 认证标签 16 字节：密文长度 = 明文长度 + 16
        assertThat(PrivateKeyCipher.extractCipherText(stored)).hasSize(privateKey.length() + 16);
        assertThat(cipher.decrypt(stored)).isEqualTo(privateKey);
    }

    @Test
    @DisplayName("同一明文两次加密得到不同密文（随机 IV 不复用）")
    void randomIvPerEncryption() {
        PrivateKeyCipher cipher = cipher(MASTER_KEY_A);
        String privateKey = "4c0883a69102937d6231471b5dbb6204fe5129617082792ae468d01a3f362318";
        String first = cipher.encrypt(privateKey);
        String second = cipher.encrypt(privateKey);

        assertThat(first).isNotEqualTo(second);
        byte[] iv1 = PrivateKeyCipher.extractIv(first);
        byte[] iv2 = PrivateKeyCipher.extractIv(second);
        assertThat(Arrays.equals(iv1, iv2)).isFalse();
        assertThat(PrivateKeyCipher.extractCipherText(first)).isNotEqualTo(PrivateKeyCipher.extractCipherText(second));
        assertThat(cipher.decrypt(first)).isEqualTo(privateKey);
        assertThat(cipher.decrypt(second)).isEqualTo(privateKey);

        // 批量加密，IV 不重复
        Set<String> ivs = new HashSet<>();
        for (int i = 0; i < 200; i++) {
            String stored = cipher.encrypt(privateKey);
            assertThat(ivs.add(Base64.getEncoder().encodeToString(PrivateKeyCipher.extractIv(stored)))).isTrue();
        }
    }

    @Test
    @DisplayName("更换主密钥无法解密；密文或 IV 被篡改时解密失败（GCM 认证）")
    void wrongKeyOrTamperedCipherFails() {
        PrivateKeyCipher cipherA = cipher(MASTER_KEY_A);
        PrivateKeyCipher cipherB = cipher(MASTER_KEY_B);
        String stored = cipherA.encrypt("4c0883a69102937d6231471b5dbb6204fe5129617082792ae468d01a3f362318");

        assertThatThrownBy(() -> cipherB.decrypt(stored)).isInstanceOf(IllegalStateException.class);

        // 篡改密文最后一个字节（认证标签部分）
        String[] parts = stored.split(":");
        byte[] cipherText = Base64.getDecoder().decode(parts[2]);
        cipherText[cipherText.length - 1] ^= 0x01;
        String tampered = parts[0] + ":" + parts[1] + ":" + Base64.getEncoder().encodeToString(cipherText);
        assertThatThrownBy(() -> cipherA.decrypt(tampered)).isInstanceOf(IllegalStateException.class);

        // 篡改 IV
        byte[] iv = Base64.getDecoder().decode(parts[1]);
        iv[0] ^= 0x01;
        String tamperedIv = parts[0] + ":" + Base64.getEncoder().encodeToString(iv) + ":" + parts[2];
        assertThatThrownBy(() -> cipherA.decrypt(tamperedIv)).isInstanceOf(IllegalStateException.class);

        // 格式非法
        assertThatThrownBy(() -> cipherA.decrypt("v2:abc:def")).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> cipherA.decrypt("not-a-cipher-text")).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> cipherA.decrypt("")).isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("主密钥缺失、非 Base64 或长度不是 32 字节时构造失败（启动即失败，不带默认弱密钥运行）")
    void invalidMasterKeyFailsFast() {
        assertThatThrownBy(() -> cipher(null)).isInstanceOf(IllegalStateException.class).hasMessageContaining("WALLET_MASTER_KEY");
        assertThatThrownBy(() -> cipher("")).isInstanceOf(IllegalStateException.class).hasMessageContaining("WALLET_MASTER_KEY");
        assertThatThrownBy(() -> cipher("not@@base64!!")).isInstanceOf(IllegalStateException.class).hasMessageContaining("Base64");
        String shortKey = Base64.getEncoder().encodeToString("1234567890abcdef".getBytes());
        assertThatThrownBy(() -> cipher(shortKey)).isInstanceOf(IllegalStateException.class).hasMessageContaining("32");
    }
}
