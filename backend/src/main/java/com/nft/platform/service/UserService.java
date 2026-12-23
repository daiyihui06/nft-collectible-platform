package com.nft.platform.service;

import com.nft.platform.common.BusinessException;
import com.nft.platform.config.BootstrapProperties;
import com.nft.platform.domain.CreatorStatus;
import com.nft.platform.domain.KycStatus;
import com.nft.platform.entity.User;
import com.nft.platform.repository.UserRepository;
import org.springframework.stereotype.Service;

/** 用户校验辅助：统一处理“用户存在、未禁用、已实名、已通过创作者审核”等前置条件。 */
@Service
public class UserService {

    private final UserRepository userRepository;
    private final BootstrapProperties bootstrapProperties;

    public UserService(UserRepository userRepository, BootstrapProperties bootstrapProperties) {
        this.userRepository = userRepository;
        this.bootstrapProperties = bootstrapProperties;
    }

    /** 用户必须存在 */
    public User getRequired(Long userId) {
        return userRepository.findById(userId)
                .orElseThrow(() -> BusinessException.notFound("USER_NOT_FOUND", "用户不存在"));
    }

    /** 用户必须存在且未被禁用（禁用用户不可进行任何交易） */
    public User requireActive(Long userId) {
        User user = getRequired(userId);
        if (user.isDisabled()) {
            throw BusinessException.forbidden("ACCOUNT_DISABLED", "账号已被禁用");
        }
        return user;
    }

    /** 用户必须存在、未禁用且实名审核已通过（购买、抽盲盒的前置条件） */
    public User requireKycApproved(Long userId) {
        User user = requireActive(userId);
        if (user.getKycStatus() != KycStatus.APPROVED) {
            throw BusinessException.forbidden("KYC_REQUIRED", "需先完成实名认证");
        }
        return user;
    }

    /** 用户必须存在、未禁用且创作者申请已通过（铸造的前置条件） */
    public User requireApprovedCreator(Long userId) {
        User user = requireActive(userId);
        if (user.getCreatorStatus() != CreatorStatus.APPROVED) {
            throw BusinessException.forbidden("CREATOR_NOT_APPROVED", "仅审核通过的创作者可以铸造");
        }
        return user;
    }

    /** 平台托管账号（预置账号 platform），用于收手续费与盲盒奖池托管 */
    public User platformAccount() {
        return userRepository.findByUsername(bootstrapProperties.getPlatformUsername())
                .orElseThrow(() -> new IllegalStateException("平台托管账号未初始化，请检查 BOOTSTRAP_PLATFORM_* 配置"));
    }

    public String platformUsername() {
        return bootstrapProperties.getPlatformUsername();
    }

    /** 通知文案里使用的展示名 */
    public String displayName(User user) {
        return user.getNickname() + "（" + user.getUsername() + "）";
    }
}
