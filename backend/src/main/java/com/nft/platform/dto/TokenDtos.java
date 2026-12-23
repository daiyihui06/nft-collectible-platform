package com.nft.platform.dto;

import com.nft.platform.domain.OrderStatus;
import com.nft.platform.domain.OrderType;
import com.nft.platform.domain.TokenStatus;
import com.nft.platform.domain.TransferType;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import java.time.LocalDateTime;

/** 我的藏品、购买、订单、转赠、挂牌相关的请求与响应 DTO。 */
public final class TokenDtos {

    private TokenDtos() {
    }

    /** 我的藏品视图 */
    public record MyTokenView(
            Long id,
            Long tokenId,
            Long seriesId,
            String seriesName,
            String category,
            String imageCid,
            TokenStatus status,
            Long resalePriceCents,
            long primaryPriceCents,
            int royaltyPercent,
            String creatorNickname,
            LocalDateTime updatedAt) {
    }

    public record GiftRequest(
            @NotBlank(message = "接收方用户名不能为空") String toUsername) {
    }

    public record GiftResponse(
            Long id,
            Long tokenId,
            String fromUsername,
            String toUsername,
            TransferType recordType,
            String txHash,
            Long blockNumber,
            TokenStatus status) {
    }

    public record ListRequest(
            @NotNull(message = "挂牌价不能为空")
            @Min(value = 1, message = "挂牌价必须大于 0（单位：分）")
            Long priceCents) {
    }

    /** 购买请求：tokenId 为链上 tokenId；idempotencyKey 全局唯一，重复使用会被拒绝 */
    public record PurchaseRequest(
            @NotNull(message = "tokenId 不能为空")
            @Positive(message = "tokenId 必须大于 0")
            Long tokenId,
            @NotBlank(message = "幂等键不能为空")
            @Size(max = 80, message = "幂等键最长 80 个字符")
            String idempotencyKey) {
    }

    /** 订单视图（买家/卖家均为平台用户 id） */
    public record OrderView(
            Long id,
            OrderType orderType,
            Long buyerId,
            String buyerUsername,
            Long sellerId,
            String sellerUsername,
            Long tokenId,
            String seriesName,
            String seriesImageCid,
            long amountCents,
            long feeCents,
            long royaltyCents,
            long sellerIncomeCents,
            OrderStatus status,
            String idempotencyKey,
            String txHash,
            Long blockNumber,
            LocalDateTime createdAt,
            LocalDateTime updatedAt) {
    }

    /** 购买结果（成功定稿后 status=COMPLETED 且带真实 txHash；失败时接口返回错误，不返回本结构） */
    public record PurchaseResult(
            Long orderId,
            OrderStatus status,
            OrderType orderType,
            Long tokenId,
            long amountCents,
            long feeCents,
            long royaltyCents,
            long sellerIncomeCents,
            String txHash,
            Long blockNumber,
            String message) {
    }
}
