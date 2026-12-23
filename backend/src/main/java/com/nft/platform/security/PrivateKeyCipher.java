package com.nft.platform.security;

import com.nft.platform.config.WalletProperties;
import org.springframework.stereotype.Component;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * 私钥加解密组件：AES-256-GCM，每次加密使用随机 12 字节 IV，认证标签 128 位。
 *
 * <p>主密钥来自环境变量 WALLET_MASTER_KEY（Base64 编码的 32 字节），缺失或长度不对时启动即失败。
 * 落库格式为 {@code v1:Base64(IV):Base64(密文||Tag)}；本类不会输出任何日志，异常信息也不包含密钥或明文。</p>
 */
@Component
public class PrivateKeyCipher {

    private static final String VERSION = "v1";
    private static final int IV_BYTES = 12;
    private static final int TAG_BITS = 128;
    private static final String TRANSFORMATION = "AES/GCM/NoPadding";

    private final SecretKeySpec keySpec;
    private final SecureRandom secureRandom = new SecureRandom();

    public PrivateKeyCipher(WalletProperties properties) {
        String configured = properties.getMasterKey();
        if (configured == null || configured.isBlank()) {
            throw new IllegalStateException("缺少环境变量 WALLET_MASTER_KEY：需为 Base64 编码的 32 字节随机主密钥");
        }
        byte[] key;
        try {
            key = Base64.getDecoder().decode(configured.trim());
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("WALLET_MASTER_KEY 不是合法的 Base64");
        }
        if (key.length != 32) {
            throw new IllegalStateException("WALLET_MASTER_KEY 解码后必须是 32 字节（AES-256）");
        }
        this.keySpec = new SecretKeySpec(key, "AES");
    }

    /** 加密明文私钥，返回可直接落库的字符串；IV 每次随机生成，绝不复用。 */
    public String encrypt(String plaintext) {
        if (plaintext == null || plaintext.isEmpty()) {
            throw new IllegalArgumentException("待加密内容不能为空");
        }
        try {
            byte[] iv = new byte[IV_BYTES];
            secureRandom.nextBytes(iv);
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, keySpec, new GCMParameterSpec(TAG_BITS, iv));
            byte[] cipherText = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
            Base64.Encoder encoder = Base64.getEncoder();
            return VERSION + ":" + encoder.encodeToString(iv) + ":" + encoder.encodeToString(cipherText);
        } catch (Exception e) {
            throw new IllegalStateException("私钥加密失败");
        }
    }

    /** 解密数据库中的密文，还原十六进制私钥；仅在需要签名交易时调用。 */
    public String decrypt(String stored) {
        if (stored == null || stored.isEmpty()) {
            throw new IllegalStateException("缺少加密私钥");
        }
        String[] parts = stored.split(":");
        if (parts.length != 3 || !VERSION.equals(parts[0])) {
            throw new IllegalStateException("加密私钥格式无法识别");
        }
        try {
            Base64.Decoder decoder = Base64.getDecoder();
            byte[] iv = decoder.decode(parts[1]);
            byte[] cipherText = decoder.decode(parts[2]);
            if (iv.length != IV_BYTES) {
                throw new IllegalStateException("加密私钥 IV 长度不合法");
            }
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, keySpec, new GCMParameterSpec(TAG_BITS, iv));
            byte[] plain = cipher.doFinal(cipherText);
            return new String(plain, StandardCharsets.UTF_8);
        } catch (IllegalStateException e) {
            throw e;
        } catch (Exception e) {
            // 不把任何密钥材料写进异常信息或日志
            throw new IllegalStateException("私钥解密失败（主密钥不匹配或密文损坏）");
        }
    }

    /** 仅供测试断言使用：解析落库格式中的 IV，验证随机性。 */
    public static byte[] extractIv(String stored) {
        String[] parts = stored.split(":");
        if (parts.length != 3) {
            throw new IllegalArgumentException("格式错误");
        }
        return Base64.getDecoder().decode(parts[1]);
    }

    /** 仅供测试使用：把密文部分还原为原始字节（不需要主密钥）。 */
    public static byte[] extractCipherText(String stored) {
        String[] parts = stored.split(":");
        if (parts.length != 3) {
            throw new IllegalArgumentException("格式错误");
        }
        return ByteBuffer.wrap(Base64.getDecoder().decode(parts[2])).array();
    }
}
