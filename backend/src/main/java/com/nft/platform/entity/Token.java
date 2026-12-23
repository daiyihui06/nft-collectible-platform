package com.nft.platform.entity;

import com.nft.platform.domain.TokenStatus;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * 藏品实体（tokens）：每份藏品一行。
 *
 * <p>tokenId 是链上编号（可空，铸造成功后回填）；id 是平台内部主键。
 * version 为乐观锁版本号：所有状态变化都用 “WHERE status = ? AND version = ?” 的条件更新完成，
 * 更新成功后 version + 1。</p>
 */
@Entity
@Table(name = "tokens")
@Getter
@Setter
@NoArgsConstructor
public class Token {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "series_id", nullable = false)
    private Long seriesId;

    /** 链上 tokenId，铸造成功后回填；铸造失败或铸造中的行此列为空 */
    @Column(name = "token_id", unique = true)
    private Long tokenId;

    /** 当前持有者 users.id（链下镜像，最终以链上 ownerOf 为准） */
    @Column(name = "owner_id", nullable = false)
    private Long ownerId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private TokenStatus status = TokenStatus.MINTING;

    /** 挂牌转售价（分），仅 LISTED 状态有值 */
    @Column(name = "resale_price_cents")
    private Long resalePriceCents;

    @Column(nullable = false)
    private int version;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;

    @PrePersist
    void prePersist() {
        LocalDateTime now = LocalDateTime.now();
        if (createdAt == null) {
            createdAt = now;
        }
        if (updatedAt == null) {
            updatedAt = now;
        }
    }

    @PreUpdate
    void preUpdate() {
        updatedAt = LocalDateTime.now();
    }
}
