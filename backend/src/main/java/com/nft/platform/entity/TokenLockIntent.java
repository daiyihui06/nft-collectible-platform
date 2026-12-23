package com.nft.platform.entity;

import com.nft.platform.domain.LockAction;
import com.nft.platform.domain.Rarity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * LOCKED 藏品的锁定意图（token_lock_intents）：每份处于 LOCKED 的 token 至多一行。
 *
 * <p>转赠、盲盒入池都是“先条件更新抢占为 LOCKED，再调链，最后定稿/回滚”。本表记录锁定来源与
 * 目标信息（接收方 / 盲盒与稀有度），与抢占在同一短事务内写入；定稿或回滚成功后删除。
 * 进程崩溃遗留的 LOCKED token 由启动对账按本表意图 + 链上 ownerOf 恢复。</p>
 */
@Entity
@Table(name = "token_lock_intents")
@Getter
@Setter
@NoArgsConstructor
public class TokenLockIntent {

    /** 对应 tokens.id（平台内部主键），一份 token 至多一条意图 */
    @Id
    @Column(name = "token_pk")
    private Long tokenPk;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private LockAction action;

    /** 锁定前的持有者（转赠的发送方 / 盲盒入池的创作者） */
    @Column(name = "sender_id", nullable = false)
    private Long senderId;

    /** 目标持有者：转赠的接收方 / 盲盒入池的平台托管账号 */
    @Column(name = "recipient_id")
    private Long recipientId;

    /** 盲盒入池时的活动 id（GIFT 为空） */
    @Column(name = "box_id")
    private Long boxId;

    /** 盲盒入池时的稀有度（GIFT 为空） */
    @Enumerated(EnumType.STRING)
    @Column(length = 20)
    private Rarity rarity;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;
}
