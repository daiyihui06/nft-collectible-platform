package com.nft.platform.security;

import org.bouncycastle.crypto.digests.KeccakDigest;
import org.bouncycastle.jce.provider.BouncyCastleProvider;

import java.math.BigInteger;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.SecureRandom;
import java.security.Security;
import java.security.interfaces.ECPrivateKey;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.util.HexFormat;

/**
 * 托管钱包密钥生成器。
 *
 * <p>使用 secp256k1 曲线（与 FISCO BCOS 3.x 的 ECDSA 账户一致）生成密钥对：
 * 地址 = Keccak-256(64 字节未压缩公钥 X||Y) 的最后 20 字节，输出 0x + 40 位十六进制；
 * 私钥输出 64 位十六进制（左侧补零）。私钥只在内存中短暂存在，调用方必须立即用 AES-GCM 加密后落库，
 * 严禁打印到日志。</p>
 */
public final class WalletGenerator {

    private static final HexFormat HEX = HexFormat.of();
    private static final BigInteger CURVE_ORDER = new BigInteger(
            "FFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFEBAAEDCE6AF48A03BBFD25E8CD0364141", 16);

    static {
        if (Security.getProvider(BouncyCastleProvider.PROVIDER_NAME) == null) {
            Security.addProvider(new BouncyCastleProvider());
        }
    }

    private final SecureRandom secureRandom = new SecureRandom();

    /** 生成结果：address 为 0x 开头的 20 字节地址；privateKeyHex 为 64 位十六进制私钥。 */
    public record Wallet(String address, String privateKeyHex) {
    }

    public Wallet generate() {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("EC", BouncyCastleProvider.PROVIDER_NAME);
            generator.initialize(new ECGenParameterSpec("secp256k1"), secureRandom);
            KeyPair keyPair = generator.generateKeyPair();

            ECPublicKey publicKey = (ECPublicKey) keyPair.getPublic();
            byte[] x = toFixed32(publicKey.getW().getAffineX());
            byte[] y = toFixed32(publicKey.getW().getAffineY());
            byte[] uncompressed = new byte[64];
            System.arraycopy(x, 0, uncompressed, 0, 32);
            System.arraycopy(y, 0, uncompressed, 32, 32);

            byte[] hash = keccak256(uncompressed);
            byte[] addressBytes = new byte[20];
            System.arraycopy(hash, 12, addressBytes, 0, 20);

            ECPrivateKey privateKey = (ECPrivateKey) keyPair.getPrivate();
            BigInteger d = privateKey.getS();
            if (d == null || d.signum() <= 0 || d.compareTo(CURVE_ORDER) >= 0) {
                throw new IllegalStateException("生成的 secp256k1 私钥不合法");
            }
            byte[] privateBytes = toFixed32(d);

            return new Wallet("0x" + HEX.formatHex(addressBytes), HEX.formatHex(privateBytes));
        } catch (Exception e) {
            throw new IllegalStateException("生成托管钱包密钥失败", e);
        }
    }

    private static byte[] keccak256(byte[] input) {
        KeccakDigest digest = new KeccakDigest(256);
        digest.update(input, 0, input.length);
        byte[] output = new byte[32];
        digest.doFinal(output, 0);
        return output;
    }

    private static byte[] toFixed32(BigInteger value) {
        byte[] raw = value.toByteArray();
        byte[] out = new byte[32];
        if (raw.length == 32) {
            System.arraycopy(raw, 0, out, 0, 32);
            return out;
        }
        if (raw.length == 33 && raw[0] == 0) {
            System.arraycopy(raw, 1, out, 0, 32);
            return out;
        }
        if (raw.length > 32) {
            throw new IllegalStateException("数值超出 32 字节");
        }
        System.arraycopy(raw, 0, out, 32 - raw.length, raw.length);
        return out;
    }
}
