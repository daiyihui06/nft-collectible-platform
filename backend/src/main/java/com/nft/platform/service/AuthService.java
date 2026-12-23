package com.nft.platform.service;

import com.nft.platform.common.BusinessException;
import com.nft.platform.domain.CreatorStatus;
import com.nft.platform.domain.KycStatus;
import com.nft.platform.domain.Role;
import com.nft.platform.dto.AuthDtos;
import com.nft.platform.entity.User;
import com.nft.platform.repository.UserRepository;
import com.nft.platform.security.JwtService;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 账号服务：注册（同时生成托管钱包）、登录、个人信息、实名申请。
 *
 * <p>注册赠送余额 1,000,000 分（显示为 10000.00 测试币）；密码用 BCrypt 哈希；
 * 私钥用 AES-256-GCM 加密后存库，任何响应都不返回密码或私钥。</p>
 */
@Service
public class AuthService {

    /** 注册赠送余额：1,000,000 分 = 10000.00 测试币 */
    public static final long REGISTER_BONUS_CENTS = 1_000_000L;

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final WalletService walletService;
    private final JwtService jwtService;
    private final NotificationService notificationService;

    public AuthService(UserRepository userRepository, PasswordEncoder passwordEncoder, WalletService walletService,
                       JwtService jwtService, NotificationService notificationService) {
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.walletService = walletService;
        this.jwtService = jwtService;
        this.notificationService = notificationService;
    }

    /** 注册：校验用户名唯一 → 生成链上地址与私钥并加密 → 赠送余额 → 签发 JWT。 */
    @Transactional
    public AuthDtos.AuthResponse register(AuthDtos.RegisterRequest request) {
        String username = request.username().trim();
        if (userRepository.existsByUsername(username)) {
            throw BusinessException.conflict("USERNAME_TAKEN", "用户名已被占用");
        }
        WalletService.GeneratedWallet wallet = walletService.generateWallet();

        User user = new User();
        user.setUsername(username);
        user.setPasswordHash(passwordEncoder.encode(request.password()));
        user.setNickname(request.nickname().trim());
        user.setRole(Role.USER);
        user.setCreatorStatus(CreatorStatus.NONE);
        user.setKycStatus(KycStatus.NONE);
        user.setBalanceCents(REGISTER_BONUS_CENTS);
        user.setChainAddress(wallet.address());
        user.setEncryptedPrivateKey(wallet.encryptedPrivateKey());
        user.setDisabled(false);
        try {
            user = userRepository.saveAndFlush(user);
        } catch (DataIntegrityViolationException e) {
            // 并发注册同名用户时由唯一索引兜底
            throw BusinessException.conflict("USERNAME_TAKEN", "用户名已被占用");
        }
        return new AuthDtos.AuthResponse(jwtService.issue(user), AuthDtos.UserView.from(user));
    }

    /** 登录：禁用用户即使密码正确也不可登录（403 ACCOUNT_DISABLED）；密码错误统一 401，不泄露账号是否存在。 */
    @Transactional(readOnly = true)
    public AuthDtos.AuthResponse login(AuthDtos.LoginRequest request) {
        User user = userRepository.findByUsername(request.username().trim())
                .orElseThrow(() -> BusinessException.unauthorized("INVALID_CREDENTIALS", "用户名或密码错误"));
        if (!passwordEncoder.matches(request.password(), user.getPasswordHash())) {
            throw BusinessException.unauthorized("INVALID_CREDENTIALS", "用户名或密码错误");
        }
        if (user.isDisabled()) {
            throw BusinessException.forbidden("ACCOUNT_DISABLED", "账号已被禁用");
        }
        return new AuthDtos.AuthResponse(jwtService.issue(user), AuthDtos.UserView.from(user));
    }

    @Transactional(readOnly = true)
    public AuthDtos.UserView me(Long userId) {
        return AuthDtos.UserView.from(userServiceGet(userId));
    }

    /** 提交实名申请：未申请或被驳回后可提交，进入 PENDING 等待管理员审核。 */
    @Transactional
    public AuthDtos.UserView submitKyc(Long userId, String realName) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> BusinessException.unauthorized("UNAUTHENTICATED", "用户不存在"));
        if (user.isDisabled()) {
            throw BusinessException.forbidden("ACCOUNT_DISABLED", "账号已被禁用");
        }
        if (user.getKycStatus() == KycStatus.PENDING) {
            throw BusinessException.conflict("KYC_PENDING", "实名申请审核中，请勿重复提交");
        }
        if (user.getKycStatus() == KycStatus.APPROVED) {
            throw BusinessException.conflict("KYC_ALREADY_APPROVED", "已完成实名认证");
        }
        user.setKycName(realName.trim());
        user.setKycStatus(KycStatus.PENDING);
        userRepository.save(user);
        notificationService.notify(userId, "实名申请已提交", "您的实名认证申请已提交，请等待管理员审核。");
        return AuthDtos.UserView.from(user);
    }

    private User userServiceGet(Long userId) {
        return userRepository.findById(userId)
                .orElseThrow(() -> BusinessException.unauthorized("UNAUTHENTICATED", "用户不存在"));
    }
}
