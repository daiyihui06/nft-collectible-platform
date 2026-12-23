package com.nft.platform.entity;

import com.nft.platform.domain.OrderStatus;
import com.nft.platform.domain.OrderType;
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
 * 订单实体（orders）：一口价首购、转售、盲盒抽取共用。
 *
 * <p>金额字段在“抢占 + 冻结”阶段即按分账规则算好写入，保证订单记录与后续入账一致：
 * amount = fee + royalty + sellerIncome（三份之和严格等于成交额）。
 * tokenId 为链上 tokenId；txHash / blockNumber 仅在链上确认后回填，绝不伪造。</p>
 */
@Entity
@Table(name = "orders")
@Getter
@Setter
@NoArgsConstructor
public class OrderRecord {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Enumerated(EnumType.STRING)
    @Column(name = "order_type", nullable = false, length = 20)
    private OrderType orderType;

    @Column(name = "buyer_id", nullable = false)
    private Long buyerId;

    /** 首购为创作者；转售为挂牌卖家；盲盒为平台托管账号 */
    @Column(name = "seller_id", nullable = false)
    private Long sellerId;

    /** 链上 tokenId */
    @Column(name = "token_id", nullable = false)
    private Long tokenId;

    @Column(name = "amount_cents", nullable = false)
    private long amountCents;

    @Column(name = "fee_cents", nullable = false)
    private long feeCents;

    @Column(name = "royalty_cents", nullable = false)
    private long royaltyCents;

    /** 卖家所得；盲盒订单中该金额归创作者（成交额 - 平台手续费） */
    @Column(name = "seller_income_cents", nullable = false)
    private long sellerIncomeCents;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private OrderStatus status = OrderStatus.PROCESSING;

    @Column(name = "idempotency_key", nullable = false, unique = true, length = 80)
    private String idempotencyKey;

    @Column(name = "tx_hash", length = 66)
    private String txHash;

    @Column(name = "block_number")
    private Long blockNumber;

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
