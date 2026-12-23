package com.nft.platform.entity;

import com.nft.platform.domain.ReviewStatus;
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

/** 藏品系列实体（series）：一次铸造请求对应一个系列，发行量 1–10 份。 */
@Entity
@Table(name = "series")
@Getter
@Setter
@NoArgsConstructor
public class Series {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "creator_id", nullable = false)
    private Long creatorId;

    @Column(nullable = false, length = 100)
    private String name;

    @Column(nullable = false, length = 50)
    private String category;

    @Column(nullable = false, length = 1000)
    private String description;

    @Column(name = "image_cid", nullable = false, length = 100)
    private String imageCid;

    @Column(name = "metadata_cid", nullable = false, length = 100)
    private String metadataCid;

    /** 元数据 JSON 的 SHA-256：0x + 64 位十六进制，即合约 mint 的 bytes32 参数 */
    @Column(name = "metadata_hash", nullable = false, length = 66)
    private String metadataHash;

    @Column(name = "price_cents", nullable = false)
    private long priceCents;

    @Column(name = "edition_count", nullable = false)
    private int editionCount;

    @Column(name = "royalty_percent", nullable = false)
    private int royaltyPercent;

    @Enumerated(EnumType.STRING)
    @Column(name = "review_status", nullable = false, length = 20)
    private ReviewStatus reviewStatus = ReviewStatus.MINTING;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    @PrePersist
    void prePersist() {
        if (createdAt == null) {
            createdAt = LocalDateTime.now();
        }
    }
}
