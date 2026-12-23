package com.nft.platform.controller;

import com.nft.platform.dto.AuthDtos;
import com.nft.platform.security.AuthUser;
import com.nft.platform.service.AuthService;
import com.nft.platform.service.NotificationService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 账号与个人中心接口：
 * <ul>
 *   <li>POST /api/auth/register、POST /api/auth/login（公开）</li>
 *   <li>GET /api/me、POST /api/me/kyc</li>
 *   <li>GET /api/me/notifications、POST /api/me/notifications/read-all</li>
 * </ul>
 */
@RestController
@RequestMapping("/api")
public class AuthController {

    private final AuthService authService;
    private final NotificationService notificationService;

    public AuthController(AuthService authService, NotificationService notificationService) {
        this.authService = authService;
        this.notificationService = notificationService;
    }

    /** 注册：生成托管钱包并赠送 1,000,000 分测试币，返回 JWT 与用户信息 */
    @PostMapping("/auth/register")
    public ResponseEntity<AuthDtos.AuthResponse> register(@Valid @RequestBody AuthDtos.RegisterRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(authService.register(request));
    }

    /** 登录：返回 JWT 与用户信息；被禁用账号返回 403 ACCOUNT_DISABLED */
    @PostMapping("/auth/login")
    public AuthDtos.AuthResponse login(@Valid @RequestBody AuthDtos.LoginRequest request) {
        return authService.login(request);
    }

    /** 当前登录用户信息（含余额、角色、创作者/实名状态、链上地址；不含密码与私钥） */
    @GetMapping("/me")
    public AuthDtos.UserView me(@AuthenticationPrincipal AuthUser user) {
        return authService.me(user.id());
    }

    /** 提交实名申请（仅提交真实姓名，进入 PENDING 等待管理员审核） */
    @PostMapping("/me/kyc")
    public AuthDtos.UserView submitKyc(@AuthenticationPrincipal AuthUser user,
                                       @Valid @RequestBody AuthDtos.KycRequest request) {
        return authService.submitKyc(user.id(), request.realName());
    }

    /** 我的站内通知（按时间倒序） */
    @GetMapping("/me/notifications")
    public List<AuthDtos.NotificationView> myNotifications(@AuthenticationPrincipal AuthUser user) {
        return notificationService.listMyNotifications(user.id());
    }

    /** 全部标为已读，返回本次标记条数 */
    @PostMapping("/me/notifications/read-all")
    public Map<String, Object> readAll(@AuthenticationPrincipal AuthUser user) {
        int updated = notificationService.markAllRead(user.id());
        return Map.of("updated", updated);
    }
}
