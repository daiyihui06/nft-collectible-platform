package com.nft.platform.dto;

import com.nft.platform.domain.CreatorStatus;
import com.nft.platform.domain.KycStatus;
import com.nft.platform.domain.Role;
import com.nft.platform.entity.User;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.time.LocalDateTime;

/** 账号、个人中心、通知相关的请求与响应 DTO。 */
public final class AuthDtos {

    private AuthDtos() {
    }

    public record RegisterRequest(
            @NotBlank(message = "用户名不能为空")
            @Pattern(regexp = "^[A-Za-z0-9_]{3,20}$", message = "用户名须为 3–20 位字母、数字或下划线")
            String username,
            @NotBlank(message = "密码不能为空")
            @Size(min = 6, max = 64, message = "密码长度须为 6–64 位")
            String password,
            @NotBlank(message = "昵称不能为空")
            @Size(max = 30, message = "昵称最长 30 个字符")
            String nickname) {
    }

    public record LoginRequest(
            @NotBlank(message = "用户名不能为空") String username,
            @NotBlank(message = "密码不能为空") String password) {
    }

    /** 登录 / 注册成功响应：JWT 令牌 + 当前用户信息（不含任何密钥材料） */
    public record AuthResponse(String token, UserView user) {
    }

    /** 用户信息视图（任何接口都不得包含 passwordHash / encryptedPrivateKey） */
    public record UserView(
            Long id,
            String username,
            String nickname,
            Role role,
            CreatorStatus creatorStatus,
            KycStatus kycStatus,
            String kycName,
            long balanceCents,
            String chainAddress,
            boolean disabled,
            LocalDateTime createdAt) {

        public static UserView from(User user) {
            return new UserView(
                    user.getId(),
                    user.getUsername(),
                    user.getNickname(),
                    user.getRole(),
                    user.getCreatorStatus(),
                    user.getKycStatus(),
                    user.getKycName(),
                    user.getBalanceCents(),
                    user.getChainAddress(),
                    user.isDisabled(),
                    user.getCreatedAt());
        }
    }

    public record KycRequest(
            @NotBlank(message = "真实姓名不能为空")
            @Size(max = 50, message = "姓名最长 50 个字符")
            String realName) {
    }

    public record NotificationView(Long id, String title, String content, boolean read, LocalDateTime createdAt) {
    }
}
