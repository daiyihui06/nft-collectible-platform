package com.nft.platform.security;

import com.nft.platform.config.JwtProperties;
import com.nft.platform.entity.User;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.springframework.stereotype.Component;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;

/**
 * JWT 服务：签发与校验 HS256 令牌。令牌 subject 为用户 id，附带 username 与 role 声明。
 * 密钥来自环境变量 JWT_SECRET，长度不足 32 字节时启动即失败。
 */
@Component
public class JwtService {

    private final SecretKey key;
    private final long expireMinutes;

    public JwtService(JwtProperties properties) {
        String secret = properties.getSecret();
        if (secret == null || secret.isBlank()) {
            throw new IllegalStateException("缺少环境变量 JWT_SECRET（至少 32 字节的随机字符串）");
        }
        byte[] keyBytes = secret.getBytes(StandardCharsets.UTF_8);
        if (keyBytes.length < 32) {
            throw new IllegalStateException("JWT_SECRET 长度不足：至少需要 32 字节");
        }
        this.key = Keys.hmacShaKeyFor(keyBytes);
        this.expireMinutes = properties.getExpireMinutes() > 0 ? properties.getExpireMinutes() : 720;
    }

    /** 为指定用户签发令牌。 */
    public String issue(User user) {
        Instant now = Instant.now();
        return Jwts.builder()
                .subject(String.valueOf(user.getId()))
                .claim("username", user.getUsername())
                .claim("role", user.getRole().name())
                .issuedAt(Date.from(now))
                .expiration(Date.from(now.plusSeconds(expireMinutes * 60)))
                .signWith(key)
                .compact();
    }

    /**
     * 解析并校验令牌（签名、过期时间），返回用户 id。
     *
     * @throws JwtException 令牌非法或已过期
     */
    public Long parseUserId(String token) {
        Claims claims = Jwts.parser().verifyWith(key).build().parseSignedClaims(token).getPayload();
        try {
            return Long.valueOf(claims.getSubject());
        } catch (NumberFormatException e) {
            throw new JwtException("令牌 subject 非法");
        }
    }

    public long getExpireMinutes() {
        return expireMinutes;
    }
}
