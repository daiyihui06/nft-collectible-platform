package com.nft.platform.dto;

import com.nft.platform.domain.ReviewStatus;
import com.nft.platform.domain.TokenStatus;
import com.nft.platform.domain.TransferType;

import java.time.LocalDateTime;
import java.util.List;

/** 集市浏览相关的响应 DTO。 */
public final class MarketDtos {

    private MarketDtos() {
    }

    /** 公开的创作者简介（不含余额、私钥等敏感信息） */
    public record CreatorBrief(Long id, String username, String nickname, String chainAddress) {
    }

    /** 公开的用户简介 */
    public record UserBrief(Long id, String username, String nickname, String chainAddress) {
    }

    /** 系列下的单份藏品摘要 */
    public record TokenBrief(
            Long id,
            Long tokenId,
            TokenStatus status,
            Long ownerId,
            String ownerUsername,
            String ownerChainAddress,
            Long resalePriceCents) {
    }

    /** 集市列表项 */
    public record SeriesSummary(
            Long id,
            String name,
            String category,
            String description,
            String imageCid,
            String metadataCid,
            String metadataHash,
            long priceCents,
            int editionCount,
            int royaltyPercent,
            ReviewStatus reviewStatus,
            CreatorBrief creator,
            long remainingCount,
            LocalDateTime createdAt) {
    }

    /** 单份藏品的链上信息（来自合约 getToken） */
    public record ChainTokenInfo(
            Long tokenId,
            String creator,
            String owner,
            String metadataHash,
            String cid,
            long mintedAt,
            boolean exists) {
    }

    /** 系列的链上信息：合约地址、链上 totalSupply、各份藏品在链上的记录 */
    public record ChainSeriesInfo(
            String contractAddress,
            String groupId,
            long onChainTotalSupply,
            List<ChainTokenInfo> tokens) {
    }

    /** 一条流转记录（含用户名，方便展示） */
    public record TransferRecordView(
            Long id,
            Long tokenId,
            Long fromUserId,
            String fromUsername,
            Long toUserId,
            String toUsername,
            TransferType recordType,
            String txHash,
            Long blockNumber,
            LocalDateTime createdAt) {
    }

    /** 集市系列详情：含剩余份数、链上信息、流转历史 */
    public record SeriesDetail(
            Long id,
            String name,
            String category,
            String description,
            String imageCid,
            String metadataCid,
            String metadataHash,
            long priceCents,
            int editionCount,
            int royaltyPercent,
            ReviewStatus reviewStatus,
            CreatorBrief creator,
            long remainingCount,
            List<TokenBrief> tokens,
            ChainSeriesInfo chain,
            List<TransferRecordView> transferHistory,
            LocalDateTime createdAt) {
    }

    /** 单份藏品详情（以链上 ownerOf 校验后返回） */
    public record TokenDetail(
            Long id,
            Long tokenId,
            Long seriesId,
            String seriesName,
            String category,
            String description,
            String imageCid,
            String metadataCid,
            String metadataHash,
            int royaltyPercent,
            long primaryPriceCents,
            Long resalePriceCents,
            TokenStatus status,
            CreatorBrief creator,
            UserBrief owner,
            String chainOwner,
            LocalDateTime createdAt,
            LocalDateTime updatedAt,
            List<TransferRecordView> transferHistory) {
    }
}
