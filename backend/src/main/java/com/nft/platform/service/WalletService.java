package com.nft.platform.service;

import com.nft.platform.entity.User;
import com.nft.platform.security.PrivateKeyCipher;
import com.nft.platform.security.WalletGenerator;
import org.springframework.stereotype.Service;

/**
 * 托管钱包服务：生成用户链上地址与私钥（私钥立即用 AES-256-GCM 加密后落库），
 * 以及在签名交易前解密私钥。明文私钥只存在于方法局部变量中，不写日志、不进 DTO。
 */
@Service
public class WalletService {

    private final WalletGenerator walletGenerator = new WalletGenerator();
    private final PrivateKeyCipher privateKeyCipher;

    public WalletService(PrivateKeyCipher privateKeyCipher) {
        this.privateKeyCipher = privateKeyCipher;
    }

    /** 新生成的钱包：address 可直接落库展示；encryptedPrivateKey 为加密后的私钥密文 */
    public record GeneratedWallet(String address, String encryptedPrivateKey) {
    }

    public GeneratedWallet generateWallet() {
        WalletGenerator.Wallet wallet = walletGenerator.generate();
        return new GeneratedWallet(wallet.address(), privateKeyCipher.encrypt(wallet.privateKeyHex()));
    }

    /** 仅在需要以该用户身份签名交易时调用 */
    public String decryptPrivateKey(User user) {
        return privateKeyCipher.decrypt(user.getEncryptedPrivateKey());
    }
}
