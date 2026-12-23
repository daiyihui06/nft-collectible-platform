package com.nft.platform.entity;

import com.nft.platform.domain.CreatorStatus;
import com.nft.platform.domain.KycStatus;
import com.nft.platform.domain.Role;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

/** 用户表实体（users）。对应托管钱包地址、加密私钥、余额、角色与审核状态。 */
@Entity
@Table(name = "users")
@Getter
@Setter
@NoArgsConstructor
public class User {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, unique = true, length = 50)
    private String username;

    @Column(name = "password_hash", nullable = false, length = 100)
    private String passwordHash;

    @Column(nullable = false, length = 50)
    private String nickname;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    private Role role = Role.USER;

    @Enumerated(EnumType.STRING)
    @Column(name = "creator_status", nullable = false, length = 10)
    private CreatorStatus creatorStatus = CreatorStatus.NONE;

    @Enumerated(EnumType.STRING)
    @Column(name = "kyc_status", nullable = false, length = 10)
    private KycStatus kycStatus = KycStatus.NONE;

    @Column(name = "kyc_name", length = 50)
    private String kycName;

    @Column(name = "balance_cents", nullable = false)
    private long balanceCents;

    @Column(name = "chain_address", nullable = false, unique = true, length = 42)
    private String chainAddress;

    /** AES-256-GCM 加密后的私钥（格式 v1:Base64(IV):Base64(密文+Tag)），任何接口与日志都不得输出 */
    @Column(name = "encrypted_private_key", nullable = false, length = 255)
    private String encryptedPrivateKey;

    @Column(nullable = false)
    private boolean disabled;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    @PrePersist
    void prePersist() {
        if (createdAt == null) {
            createdAt = LocalDateTime.now();
        }
    }
}
