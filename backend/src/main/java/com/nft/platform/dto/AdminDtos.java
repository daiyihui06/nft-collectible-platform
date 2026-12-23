package com.nft.platform.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.Map;

/** 管理后台与链状态相关的请求与响应 DTO。 */
public final class AdminDtos {

    private AdminDtos() {
    }

    public record SeriesReviewRequest(
            @NotNull(message = "seriesId 不能为空") Long seriesId,
            @NotNull(message = "approved 不能为空") Boolean approved,
            @Size(max = 500, message = "审核意见最长 500 个字符") String reason) {
    }

    public record CreatorApplicationReviewRequest(
            @NotNull(message = "applicationId 不能为空") Long applicationId,
            @NotNull(message = "approved 不能为空") Boolean approved,
            @Size(max = 500, message = "审核意见最长 500 个字符") String reason) {
    }

    public record KycReviewRequest(
            @NotNull(message = "userId 不能为空") Long userId,
            @NotNull(message = "approved 不能为空") Boolean approved,
            @Size(max = 500, message = "审核意见最长 500 个字符") String reason) {
    }

    /** 禁用 / 解禁请求；不传 disabled 时默认 true（禁用） */
    public record DisableUserRequest(Boolean disabled) {
    }

    /** 管理后台统计 */
    public record StatsView(
            long totalUsers,
            long approvedCreators,
            long pendingCreatorApplications,
            long pendingKyc,
            Map<String, Long> seriesByStatus,
            Map<String, Long> tokensByStatus,
            long totalOrders,
            long processingOrders,
            long completedOrders,
            long failedOrders,
            Map<String, Long> ordersByType,
            long completedVolumeCents,
            long completedFeeCents,
            long completedRoyaltyCents,
            long completedSellerIncomeCents,
            long blindBoxCount) {
    }

    /** 链状态：区块高度、节点数、合约地址、totalSupply */
    public record ChainStatusView(
            long blockNumber,
            int nodeCount,
            String contractAddress,
            long totalSupply,
            String groupId) {
    }
}
