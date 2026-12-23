package com.nft.platform.entity;

import com.nft.platform.domain.BoxItemStatus;
import com.nft.platform.domain.Rarity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * 盲盒奖池实体（blind_box_items）。
 *
 * <p>tokenId 为链上 tokenId，全表唯一；version 为乐观锁版本号，
 * 抽取与归还都用 “WHERE status = ? AND version = ?” 的条件更新完成。</p>
 */
@Entity
@Table(name = "blind_box_items")
@Getter
@Setter
@NoArgsConstructor
public class BlindBoxItem {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "box_id", nullable = false)
    private Long boxId;

    @Column(name = "token_id", nullable = false, unique = true)
    private Long tokenId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private Rarity rarity;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private BoxItemStatus status = BoxItemStatus.AVAILABLE;

    @Column(name = "drawn_by")
    private Long drawnBy;

    @Column(name = "drawn_at")
    private LocalDateTime drawnAt;

    @Column(nullable = false)
    private int version;
}
