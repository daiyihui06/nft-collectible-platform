package com.nft.platform.security;

import com.nft.platform.domain.Role;

/** 认证主体：放入 SecurityContext 的当前登录用户信息（不含密码、私钥等敏感字段）。 */
public record AuthUser(Long id, String username, Role role) {
}
