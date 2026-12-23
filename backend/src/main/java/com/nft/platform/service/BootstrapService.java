package com.nft.platform.service;

import com.nft.platform.config.BootstrapProperties;
import com.nft.platform.domain.CreatorStatus;
import com.nft.platform.domain.KycStatus;
import com.nft.platform.domain.Role;
import com.nft.platform.entity.User;
import com.nft.platform.repository.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 系统预置账号初始化（幂等）：启动时按环境变量创建 admin 与 platform。
 *
 * <p>两个账号都拥有托管钱包地址与加密私钥。账号已存在时直接跳过，不重置密码、不改余额。
 * 密码缺失时启动失败（避免出现默认弱口令）。</p>
 */
@Service
public class BootstrapService {

    private static final Logger log = LoggerFactory.getLogger(BootstrapService.class);

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final WalletService walletService;
    private final BootstrapProperties properties;

    public BootstrapService(UserRepository userRepository, PasswordEncoder passwordEncoder,
                            WalletService walletService, BootstrapProperties properties) {
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.walletService = walletService;
        this.properties = properties;
    }

    @Transactional
    public void ensurePresetAccounts() {
        if (isBlank(properties.getAdminPassword())) {
            throw new IllegalStateException("缺少环境变量 BOOTSTRAP_ADMIN_PASSWORD（预置管理员 admin 的初始密码）");
        }
        if (isBlank(properties.getPlatformPassword())) {
            throw new IllegalStateException("缺少环境变量 BOOTSTRAP_PLATFORM_PASSWORD（预置平台账号 platform 的初始密码）");
        }
        if (properties.getAdminUsername().equals(properties.getPlatformUsername())) {
            throw new IllegalStateException("BOOTSTRAP_ADMIN_USERNAME 与 BOOTSTRAP_PLATFORM_USERNAME 不能相同");
        }
        ensureAccount(properties.getAdminUsername(), properties.getAdminPassword(), properties.getAdminNickname(),
                Role.ADMIN, KycStatus.NONE, "管理员");
        ensureAccount(properties.getPlatformUsername(), properties.getPlatformPassword(), properties.getPlatformNickname(),
                Role.USER, KycStatus.APPROVED, "平台托管账号");
    }

    private void ensureAccount(String username, String password, String nickname, Role role, KycStatus kycStatus, String label) {
        if (userRepository.existsByUsername(username)) {
            log.info("预置{}账号 {} 已存在，跳过初始化", label, username);
            return;
        }
        WalletService.GeneratedWallet wallet = walletService.generateWallet();
        User user = new User();
        user.setUsername(username);
        user.setPasswordHash(passwordEncoder.encode(password));
        user.setNickname(nickname);
        user.setRole(role);
        user.setCreatorStatus(CreatorStatus.NONE);
        user.setKycStatus(kycStatus);
        user.setBalanceCents(0L);
        user.setChainAddress(wallet.address());
        user.setEncryptedPrivateKey(wallet.encryptedPrivateKey());
        user.setDisabled(false);
        userRepository.save(user);
        log.info("已创建预置{}账号 {}，链上地址 {}", label, username, wallet.address());
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
