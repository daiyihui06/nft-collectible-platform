package com.nft.platform.service;

import com.nft.platform.domain.ReviewStatus;
import com.nft.platform.domain.TokenStatus;
import com.nft.platform.dto.MarketDtos;
import com.nft.platform.dto.TokenDtos;
import com.nft.platform.entity.OrderRecord;
import com.nft.platform.entity.Series;
import com.nft.platform.entity.Token;
import com.nft.platform.entity.TransferRecord;
import com.nft.platform.entity.User;
import com.nft.platform.repository.SeriesRepository;
import com.nft.platform.repository.TokenRepository;
import com.nft.platform.repository.TransferRecordRepository;
import com.nft.platform.repository.UserRepository;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** DTO 装配工具：把实体转换为对外视图，批量查询用户名避免逐条查询。 */
@Component
public class ViewMapper {

    private final UserRepository userRepository;
    private final TokenRepository tokenRepository;
    private final SeriesRepository seriesRepository;
    private final TransferRecordRepository transferRecordRepository;

    public ViewMapper(UserRepository userRepository, TokenRepository tokenRepository,
                      SeriesRepository seriesRepository, TransferRecordRepository transferRecordRepository) {
        this.userRepository = userRepository;
        this.tokenRepository = tokenRepository;
        this.seriesRepository = seriesRepository;
        this.transferRecordRepository = transferRecordRepository;
    }

    public MarketDtos.UserBrief toUserBrief(User user) {
        return new MarketDtos.UserBrief(user.getId(), user.getUsername(), user.getNickname(), user.getChainAddress());
    }

    public MarketDtos.CreatorBrief toCreatorBrief(User user) {
        return new MarketDtos.CreatorBrief(user.getId(), user.getUsername(), user.getNickname(), user.getChainAddress());
    }

    public MarketDtos.TokenBrief toTokenBrief(Token token, User owner) {
        return new MarketDtos.TokenBrief(
                token.getId(),
                token.getTokenId(),
                token.getStatus(),
                token.getOwnerId(),
                owner == null ? null : owner.getUsername(),
                owner == null ? null : owner.getChainAddress(),
                token.getResalePriceCents());
    }

    /** 流转记录 → 视图（批量查用户名） */
    public List<MarketDtos.TransferRecordView> toTransferViews(List<TransferRecord> records) {
        if (records.isEmpty()) {
            return List.of();
        }
        Set<Long> userIds = new HashSet<>();
        for (TransferRecord record : records) {
            if (record.getFromUserId() != null) {
                userIds.add(record.getFromUserId());
            }
            userIds.add(record.getToUserId());
        }
        Map<Long, User> users = new HashMap<>();
        userRepository.findAllById(userIds).forEach(u -> users.put(u.getId(), u));

        List<MarketDtos.TransferRecordView> views = new ArrayList<>(records.size());
        for (TransferRecord record : records) {
            User from = record.getFromUserId() == null ? null : users.get(record.getFromUserId());
            User to = users.get(record.getToUserId());
            views.add(new MarketDtos.TransferRecordView(
                    record.getId(),
                    record.getTokenId(),
                    record.getFromUserId(),
                    from == null ? null : from.getUsername(),
                    record.getToUserId(),
                    to == null ? null : to.getUsername(),
                    record.getRecordType(),
                    record.getTxHash(),
                    record.getBlockNumber(),
                    record.getCreatedAt()));
        }
        return views;
    }

    /** 订单 → 视图（调用方批量准备 buyer / seller / token / series，避免 N+1） */
    public TokenDtos.OrderView toOrderView(OrderRecord order, User buyer, User seller, Token token, Series series) {
        return new TokenDtos.OrderView(
                order.getId(),
                order.getOrderType(),
                order.getBuyerId(),
                buyer == null ? null : buyer.getUsername(),
                order.getSellerId(),
                seller == null ? null : seller.getUsername(),
                order.getTokenId(),
                series == null ? null : series.getName(),
                series == null ? null : series.getImageCid(),
                order.getAmountCents(),
                order.getFeeCents(),
                order.getRoyaltyCents(),
                order.getSellerIncomeCents(),
                order.getStatus(),
                order.getIdempotencyKey(),
                order.getTxHash(),
                order.getBlockNumber(),
                order.getCreatedAt(),
                order.getUpdatedAt());
    }

    /** 交易流水展示：金额（分）转成两位小数的测试币字符串，仅用于通知文案 */
    public static String formatYuan(long cents) {
        long yuan = cents / 100;
        long fen = Math.abs(cents % 100);
        return yuan + "." + (fen < 10 ? "0" + fen : String.valueOf(fen));
    }

    /** 查询某系列下所有已上链的 tokenId 对应的流转记录（按时间倒序） */
    public List<TransferRecord> seriesTransferRecords(List<Token> tokens) {
        List<Long> onChainIds = tokens.stream().map(Token::getTokenId).filter(java.util.Objects::nonNull).toList();
        if (onChainIds.isEmpty()) {
            return List.of();
        }
        return transferRecordRepository.findByTokenIdInOrderByIdDesc(onChainIds);
    }

    /** 审核状态等枚举的展示辅助 */
    public static boolean isApproved(Series series) {
        return series.getReviewStatus() == ReviewStatus.APPROVED;
    }

    /** 可公开查看的 token 状态（未上链或审核未通过的不对外展示） */
    public static boolean isPubliclyVisible(TokenStatus status) {
        return status == TokenStatus.ON_SALE || status == TokenStatus.LISTED || status == TokenStatus.OWNED
                || status == TokenStatus.IN_BLIND_BOX;
    }
}
