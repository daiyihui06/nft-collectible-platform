package com.nft.platform.dto;

import com.nft.platform.domain.ApplicationStatus;
import com.nft.platform.domain.OrderStatus;
import com.nft.platform.domain.OrderType;
import com.nft.platform.domain.ReviewStatus;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.time.LocalDateTime;
import java.util.List;

/** 创作者中心相关的请求与响应 DTO。 */
public final class CreatorDtos {

    private CreatorDtos() {
    }

    public record CreatorApplyRequest(
            @NotBlank(message = "申请理由不能为空")
            @Size(max = 500, message = "申请理由最长 500 个字符")
            String reason) {
    }

    /** 创作者申请审核记录视图 */
    public record ApplicationView(
            Long id,
            Long userId,
            String username,
            String nickname,
            String reason,
            ApplicationStatus status,
            LocalDateTime createdAt,
            LocalDateTime reviewedAt) {
    }

    /** 创作者自己的系列视图（含每份藏品的状态与链上编号） */
    public record CreatorSeriesView(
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
            LocalDateTime createdAt,
            List<MarketDtos.TokenBrief> tokens) {
    }

    /** 创作者收益明细项：creatorIncomeCents 为该创作者从这笔订单实际获得的金额 */
    public record CreatorSaleView(
            Long orderId,
            OrderType orderType,
            Long tokenId,
            String seriesName,
            Long buyerId,
            String buyerUsername,
            long amountCents,
            long feeCents,
            long royaltyCents,
            long sellerIncomeCents,
            long creatorIncomeCents,
            OrderStatus status,
            LocalDateTime createdAt) {
    }

    public record CreatorSalesResponse(long totalIncomeCents, List<CreatorSaleView> sales) {
    }
}
