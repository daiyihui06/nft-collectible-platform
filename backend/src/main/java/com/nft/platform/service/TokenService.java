package com.nft.platform.service;

import com.nft.platform.chain.ChainRevertException;
import com.nft.platform.chain.ChainService;
import com.nft.platform.chain.ChainTxResult;
import com.nft.platform.chain.ChainUnavailableException;
import com.nft.platform.common.BusinessException;
import com.nft.platform.domain.LockAction;
import com.nft.platform.domain.TokenStatus;
import com.nft.platform.domain.TransferType;
import com.nft.platform.dto.TokenDtos;
import com.nft.platform.entity.Series;
import com.nft.platform.entity.Token;
import com.nft.platform.entity.TokenLockIntent;
import com.nft.platform.entity.TransferRecord;
import com.nft.platform.entity.User;
import com.nft.platform.repository.SeriesRepository;
import com.nft.platform.repository.TokenLockIntentRepository;
import com.nft.platform.repository.TokenRepository;
import com.nft.platform.repository.TransferRecordRepository;
import com.nft.platform.repository.UserRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 我的藏品服务：查看、转赠、挂牌、下架。
 *
 * <p>转赠（并发一致性修复后顺序）：仅 OWNED 可转 → 先在短事务内条件更新抢占 OWNED→LOCKED（状态 + version + 持有者匹配）
 * 并写入锁定意图 → 抢占成功才用发送者私钥调用链上 transfer（链调用不在数据库事务内）→
 * 链上成功后定稿 LOCKED→OWNED 且 owner=接收方，写 GIFT 流转记录与通知；链上明确拒绝或探测确认仍为发送方时恢复 OWNED；
 * 结果未知保持 LOCKED 并明确报错，由启动对账按链上 ownerOf 恢复。LISTED / IN_BLIND_BOX 的藏品不可转赠。
 * 挂牌：仅 OWNED 可挂，设价后 LISTED；下架恢复 OWNED 并清空挂牌价。</p>
 */
@Service
public class TokenService {

    private final TokenRepository tokenRepository;
    private final SeriesRepository seriesRepository;
    private final UserRepository userRepository;
    private final TransferRecordRepository transferRecordRepository;
    private final TokenLockIntentRepository tokenLockIntentRepository;
    private final ChainService chainService;
    private final WalletService walletService;
    private final UserService userService;
    private final NotificationService notificationService;
    private final TransactionTemplate transactionTemplate;

    public TokenService(TokenRepository tokenRepository, SeriesRepository seriesRepository,
                        UserRepository userRepository, TransferRecordRepository transferRecordRepository,
                        TokenLockIntentRepository tokenLockIntentRepository,
                        ChainService chainService, WalletService walletService, UserService userService,
                        NotificationService notificationService, TransactionTemplate transactionTemplate) {
        this.tokenRepository = tokenRepository;
        this.seriesRepository = seriesRepository;
        this.userRepository = userRepository;
        this.transferRecordRepository = transferRecordRepository;
        this.tokenLockIntentRepository = tokenLockIntentRepository;
        this.chainService = chainService;
        this.walletService = walletService;
        this.userService = userService;
        this.notificationService = notificationService;
        this.transactionTemplate = transactionTemplate;
    }

    /** 我的藏品：当前持有且可操作的藏品（OWNED 持有中 / LISTED 挂牌中） */
    @Transactional(readOnly = true)
    public List<TokenDtos.MyTokenView> myTokens(Long userId) {
        userService.requireActive(userId);
        List<Token> tokens = tokenRepository.findByOwnerIdAndStatusInOrderByIdDesc(userId,
                List.of(TokenStatus.OWNED, TokenStatus.LISTED));
        List<TokenDtos.MyTokenView> views = new ArrayList<>(tokens.size());
        for (Token token : tokens) {
            views.add(toMyTokenView(token));
        }
        return views;
    }

    public TokenDtos.MyTokenView getMyTokenView(Long tokenPk) {
        Token token = tokenRepository.findById(tokenPk)
                .orElseThrow(() -> BusinessException.notFound("TOKEN_NOT_FOUND", "藏品不存在"));
        return toMyTokenView(token);
    }

    private TokenDtos.MyTokenView toMyTokenView(Token token) {
        Series series = seriesRepository.findById(token.getSeriesId()).orElse(null);
        User creator = series == null ? null : userRepository.findById(series.getCreatorId()).orElse(null);
        return new TokenDtos.MyTokenView(
                token.getId(), token.getTokenId(), token.getSeriesId(),
                series == null ? null : series.getName(),
                series == null ? null : series.getCategory(),
                series == null ? null : series.getImageCid(),
                token.getStatus(), token.getResalePriceCents(),
                series == null ? 0L : series.getPriceCents(),
                series == null ? 0 : series.getRoyaltyPercent(),
                creator == null ? null : creator.getNickname(),
                token.getUpdatedAt());
    }

    // ------------------------------------------------------------------
    // 转赠
    // ------------------------------------------------------------------

    public TokenDtos.GiftResponse gift(Long userId, Long tokenPk, String toUsername) {
        User sender = userService.requireActive(userId);
        Token token = requireOwnedToken(userId, tokenPk);
        if (token.getTokenId() == null) {
            throw BusinessException.conflict("TOKEN_NOT_ON_CHAIN", "藏品尚未上链，无法转赠");
        }
        if (token.getStatus() != TokenStatus.OWNED) {
            throw BusinessException.conflict("TOKEN_NOT_GIFTABLE",
                    "仅持有中（OWNED）的藏品可以转赠，当前状态：" + token.getStatus());
        }
        User recipient = userRepository.findByUsername(toUsername.trim())
                .orElseThrow(() -> BusinessException.notFound("RECIPIENT_NOT_FOUND", "接收方用户不存在"));
        if (recipient.getId().equals(userId)) {
            throw BusinessException.badRequest("CANNOT_GIFT_TO_SELF", "不能转赠给自己");
        }
        if (recipient.isDisabled()) {
            throw BusinessException.conflict("RECIPIENT_DISABLED", "接收方账号已被禁用");
        }

        long onChainTokenId = token.getTokenId();
        int expectedVersion = token.getVersion();
        String senderAddress = sender.getChainAddress();
        String recipientAddress = recipient.getChainAddress();
        String senderPrivateKey;
        try {
            senderPrivateKey = walletService.decryptPrivateKey(sender);
        } catch (RuntimeException e) {
            throw BusinessException.badGateway("SENDER_SIGNING_KEY_UNAVAILABLE", "转出方签名密钥不可用，转赠失败");
        }

        // 1) 上链前条件更新抢占：OWNED -> LOCKED（状态 + version + 持有者同时匹配），并写锁定意图。
        //    与挂牌/下架/购买/盲盒入池互斥；抢占失败说明状态已被并发修改，直接报错，不调链不改归属。
        Boolean claimed = transactionTemplate.execute(status -> {
            LocalDateTime now = LocalDateTime.now();
            int locked = tokenRepository.lockToken(tokenPk, TokenStatus.OWNED, expectedVersion, userId,
                    TokenStatus.LOCKED, now);
            if (locked == 0) {
                return false;
            }
            TokenLockIntent intent = new TokenLockIntent();
            intent.setTokenPk(tokenPk);
            intent.setAction(LockAction.GIFT);
            intent.setSenderId(userId);
            intent.setRecipientId(recipient.getId());
            intent.setCreatedAt(now);
            tokenLockIntentRepository.saveAndFlush(intent);
            return true;
        });
        if (!Boolean.TRUE.equals(claimed)) {
            throw BusinessException.conflict("TOKEN_STATE_CHANGED", "藏品状态已变化，无法转赠，请刷新后重试");
        }

        // 2) 链上转移（不在数据库事务内）：成功 → 定稿；明确拒绝/确认仍为发送方 → 恢复 OWNED；
        //    结果未知 → 保持 LOCKED 等待启动对账，绝不乱改归属
        String txHash = null;
        Long blockNumber = null;
        try {
            ChainTxResult result = chainService.transfer(senderPrivateKey, onChainTokenId, recipientAddress);
            txHash = result.txHash();
            blockNumber = result.blockNumber();
        } catch (ChainRevertException e) {
            // 链上明确失败：恢复 OWNED（归属不变），清除锁定意图
            restoreGiftLock(tokenPk, userId);
            throw BusinessException.conflict("CHAIN_TRANSFER_REJECTED", "链上转移被拒绝，转赠失败：" + e.getMessage());
        } catch (ChainUnavailableException e) {
            // 结果未知：先查链上 ownerOf，绝不盲目重发
            String chainOwner;
            try {
                chainOwner = chainService.ownerOf(onChainTokenId);
            } catch (RuntimeException probeError) {
                // 探测也失败：保持 LOCKED，等待启动对账
                throw BusinessException.serviceUnavailable("CHAIN_STATUS_UNKNOWN",
                        "链上结果未知，藏品已锁定等待系统对账，请稍后刷新查看藏品归属");
            }
            if (chainOwner != null && chainOwner.equalsIgnoreCase(recipientAddress)) {
                // 链上其实已转给接收方：补记数据库（txHash 未知则留空，不伪造）
                txHash = null;
                blockNumber = null;
            } else if (chainOwner != null && chainOwner.equalsIgnoreCase(senderAddress)) {
                // 确认仍是发送方：恢复 OWNED
                restoreGiftLock(tokenPk, userId);
                throw BusinessException.serviceUnavailable("CHAIN_UNAVAILABLE", "链节点不可用，转赠失败");
            } else {
                // 归属既不是发送方也不是接收方（或为空）：保持 LOCKED，等待对账，不猜测
                throw BusinessException.serviceUnavailable("CHAIN_STATUS_UNKNOWN",
                        "链上结果未知，藏品已锁定等待系统对账，请稍后刷新查看藏品归属");
            }
        }

        // 3) 链上成功（或探测确认已转到接收方）：LOCKED -> OWNED 且 owner=接收方，写流转记录与通知，删除锁定意图
        final String finalTxHash = txHash;
        final Long finalBlockNumber = blockNumber;
        try {
            transactionTemplate.executeWithoutResult(status -> {
                LocalDateTime now = LocalDateTime.now();
                int updated = tokenRepository.transferOwnership(tokenPk, TokenStatus.LOCKED, userId,
                        TokenStatus.OWNED, recipient.getId(), now);
                if (updated == 0) {
                    throw new IllegalStateException("转赠定稿失败：藏品不处于 LOCKED 状态或持有者已变化");
                }
                TransferRecord record = new TransferRecord();
                record.setTokenId(onChainTokenId);
                record.setFromUserId(userId);
                record.setToUserId(recipient.getId());
                record.setRecordType(TransferType.GIFT);
                record.setTxHash(finalTxHash);
                record.setBlockNumber(finalBlockNumber);
                transferRecordRepository.save(record);
                tokenLockIntentRepository.deleteByTokenPk(tokenPk);

                notificationService.notify(recipient.getId(), "收到转赠",
                        "用户 " + userService.displayName(sender) + " 向您转赠了第 " + onChainTokenId + " 号藏品。");
                notificationService.notify(userId, "转赠成功",
                        "您已将第 " + onChainTokenId + " 号藏品转赠给 " + userService.displayName(recipient) + "。");
            });
        } catch (RuntimeException e) {
            // 链上已转过但本地定稿失败：保持 LOCKED，由启动对账按 ownerOf 补记
            throw BusinessException.serviceUnavailable("GIFT_FINALIZE_PENDING",
                    "链上转移已完成但本地记账未完成，藏品保持锁定等待系统对账");
        }

        return new TokenDtos.GiftResponse(tokenPk, onChainTokenId, sender.getUsername(), recipient.getUsername(),
                TransferType.GIFT, txHash, blockNumber, TokenStatus.OWNED);
    }

    /** 转赠失败回滚：LOCKED -> OWNED（持有者保持发送方）并删除锁定意图 */
    private void restoreGiftLock(Long tokenPk, Long senderId) {
        transactionTemplate.executeWithoutResult(status -> {
            int restored = tokenRepository.restoreStatus(tokenPk, TokenStatus.LOCKED, senderId,
                    TokenStatus.OWNED, LocalDateTime.now());
            if (restored == 0) {
                throw new IllegalStateException("转赠回滚失败：藏品不处于 LOCKED 状态");
            }
            tokenLockIntentRepository.deleteByTokenPk(tokenPk);
        });
    }

    // ------------------------------------------------------------------
    // 挂牌 / 下架
    // ------------------------------------------------------------------

    /** 挂牌：仅 OWNED 可挂，设价（分）后状态变为 LISTED */
    @Transactional
    public TokenDtos.MyTokenView listForSale(Long userId, Long tokenPk, long priceCents) {
        userService.requireActive(userId);
        if (priceCents <= 0) {
            throw BusinessException.badRequest("VALIDATION_ERROR", "挂牌价必须大于 0（单位：分）");
        }
        Token token = requireOwnedToken(userId, tokenPk);
        if (token.getTokenId() == null) {
            throw BusinessException.conflict("TOKEN_NOT_ON_CHAIN", "藏品尚未上链，无法挂牌");
        }
        if (token.getStatus() != TokenStatus.OWNED) {
            throw BusinessException.conflict("TOKEN_NOT_LISTABLE",
                    "仅持有中（OWNED）的藏品可以挂牌，当前状态：" + token.getStatus());
        }
        int updated = tokenRepository.listForSale(token.getId(), TokenStatus.OWNED, token.getVersion(), userId,
                TokenStatus.LISTED, priceCents, LocalDateTime.now());
        if (updated == 0) {
            throw BusinessException.conflict("TOKEN_STATE_CHANGED", "藏品状态已变化，请刷新后重试");
        }
        return getMyTokenView(tokenPk);
    }

    /** 下架：仅 LISTED 可下架，恢复 OWNED 并清空挂牌价 */
    @Transactional
    public TokenDtos.MyTokenView unlist(Long userId, Long tokenPk) {
        userService.requireActive(userId);
        Token token = requireOwnedToken(userId, tokenPk);
        if (token.getStatus() != TokenStatus.LISTED) {
            throw BusinessException.conflict("TOKEN_NOT_LISTED",
                    "仅挂牌中（LISTED）的藏品可以下架，当前状态：" + token.getStatus());
        }
        int updated = tokenRepository.unlist(token.getId(), TokenStatus.LISTED, token.getVersion(), userId,
                TokenStatus.OWNED, LocalDateTime.now());
        if (updated == 0) {
            throw BusinessException.conflict("TOKEN_STATE_CHANGED", "藏品状态已变化，请刷新后重试");
        }
        return getMyTokenView(tokenPk);
    }

    private Token requireOwnedToken(Long userId, Long tokenPk) {
        Token token = tokenRepository.findById(tokenPk)
                .orElseThrow(() -> BusinessException.notFound("TOKEN_NOT_FOUND", "藏品不存在"));
        if (!token.getOwnerId().equals(userId)) {
            throw BusinessException.forbidden("NOT_TOKEN_OWNER", "您不是该藏品的持有者");
        }
        return token;
    }
}
