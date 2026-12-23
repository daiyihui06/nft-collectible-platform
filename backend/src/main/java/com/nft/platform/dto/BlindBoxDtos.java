package com.nft.platform.dto;

import com.nft.platform.domain.BoxItemStatus;
import com.nft.platform.domain.BoxStatus;
import com.nft.platform.domain.OrderStatus;
import com.nft.platform.domain.Rarity;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import java.time.LocalDateTime;
import java.util.List;

/** 盲盒相关的请求与响应 DTO。 */
public final class BlindBoxDtos {

    private BlindBoxDtos() {
    }

    public record CreateBoxRequest(
            @NotBlank(message = "盲盒名称不能为空")
            @Size(max = 100, message = "盲盒名称最长 100 个字符")
            String name,
            @NotNull(message = "抽取价格不能为空")
            @Positive(message = "抽取价格必须大于 0（单位：分）")
            Long priceCents) {
    }

    public record ItemSpec(
            @NotNull(message = "tokenId 不能为空") @Positive(message = "tokenId 必须大于 0") Long tokenId,
            @NotNull(message = "稀有度不能为空") Rarity rarity) {
    }

    /** 批量入池请求：逐件用创作者私钥转给平台托管，任一失败整批回滚 */
    public record AddItemsRequest(
            @NotEmpty(message = "入池列表不能为空")
            @Size(max = 50, message = "单次最多入池 50 件")
            @Valid List<ItemSpec> items) {
    }

    /** 盲盒列表项 */
    public record BoxView(
            Long id,
            String name,
            long priceCents,
            BoxStatus status,
            long totalItems,
            long remainingItems,
            LocalDateTime createdAt) {
    }

    /** 奖池中单件奖品（仅公开稀有度与状态，不泄露额外信息） */
    public record BoxItemView(Long tokenId, Rarity rarity, BoxItemStatus status) {
    }

    /** 按稀有度统计的奖池构成 */
    public record RarityPool(Rarity rarity, long total, long remaining) {
    }

    /** 盲盒详情：奖池构成与剩余公开 */
    public record BoxDetailView(
            Long id,
            String name,
            long priceCents,
            BoxStatus status,
            long totalItems,
            long remainingItems,
            List<RarityPool> pool,
            List<BoxItemView> items,
            LocalDateTime createdAt) {
    }

    public record DrawRequest(
            @Size(max = 80, message = "幂等键最长 80 个字符") String idempotencyKey) {
    }

    /** 抽取成功后的揭晓结果 */
    public record DrawResponse(
            Long orderId,
            Long boxId,
            Long tokenId,
            Long seriesId,
            String seriesName,
            String imageCid,
            Rarity rarity,
            long amountCents,
            long feeCents,
            long royaltyCents,
            long sellerIncomeCents,
            OrderStatus status,
            String txHash,
            Long blockNumber,
            long remainingItems,
            BoxStatus boxStatus) {
    }
}
