package com.nft.platform.service;

import com.nft.platform.chain.ChainService;
import com.nft.platform.domain.BoxItemStatus;
import com.nft.platform.domain.LockAction;
import com.nft.platform.domain.OrderStatus;
import com.nft.platform.domain.OrderType;
import com.nft.platform.domain.TokenStatus;
import com.nft.platform.domain.TransferType;
import com.nft.platform.entity.BlindBoxItem;
import com.nft.platform.entity.OrderRecord;
import com.nft.platform.entity.Token;
import com.nft.platform.entity.TokenLockIntent;
import com.nft.platform.entity.TransferRecord;
import com.nft.platform.entity.User;
import com.nft.platform.repository.BlindBoxItemRepository;
import com.nft.platform.repository.BlindBoxRepository;
import com.nft.platform.repository.OrderRepository;
import com.nft.platform.repository.TokenLockIntentRepository;
import com.nft.platform.repository.TokenRepository;
import com.nft.platform.repository.TransferRecordRepository;
import com.nft.platform.repository.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;

/**
 * 崩溃恢复服务（应用启动时执行）。
 *
 * <p>一、扫描所有 PROCESSING 订单，按订单的 tokenId 查询链上 ownerOf：
 * <ul>
 *   <li>链上持有者已是买家 → 说明链上转移其实已经成功，补走定稿入账（txHash / blockNumber 无从得知时留空，绝不伪造）；</li>
 *   <li>链上持有者仍是卖家（盲盒订单为平台托管账号）→ 说明链上未转出，退款并把 token / 奖品恢复原状态，订单 FAILED；</li>
 *   <li>链不可达或归属既不是买家也不是卖家 → 保持 PROCESSING，记录错误日志，等待下次启动再次核对，不做任何猜测性处理。</li>
 * </ul>
 *
 * <p>二、扫描无对应 PROCESSING 订单的 LOCKED token（转赠 / 盲盒入池抢占后进程崩溃遗留），按 token_lock_intents
 * 记录的动作与链上 ownerOf 恢复：
 * <ul>
 *   <li>转赠：链上 owner 仍是发送方 → 恢复 OWNED（owner 不变）；已是接收方（或链上对应的已知用户）→
 *       定稿为 OWNED（owner=接收方）并补写 GIFT 流转记录（txHash 留空，不伪造）；</li>
 *   <li>盲盒入池：链上 owner 仍是创作者 → 恢复 ON_SALE；已是 platform → 定稿为 IN_BLIND_BOX（owner=platform）、
 *       补写 blind_box_items(AVAILABLE) 与 BLIND_BOX_IN 流转记录（txHash 留空，不伪造）；</li>
 *   <li>无锁定意图的遗留 LOCKED token 按转赠语义处理（链上 owner 是持有者本人 → OWNED 本人；是平台已知其他用户 →
 *       OWNED 该用户）；</li>
 *   <li>链不可用 / 归属无法识别 → 保持 LOCKED，记录日志，不乱改。</li>
 * </ul>
 * 恢复过程绝不重发链上 transfer。</p>
 */
@Service
public class RecoveryService {

    private static final Logger log = LoggerFactory.getLogger(RecoveryService.class);

    private final OrderRepository orderRepository;
    private final UserRepository userRepository;
    private final TokenRepository tokenRepository;
    private final TokenLockIntentRepository tokenLockIntentRepository;
    private final BlindBoxRepository blindBoxRepository;
    private final BlindBoxItemRepository blindBoxItemRepository;
    private final TransferRecordRepository transferRecordRepository;
    private final ChainService chainService;
    private final PurchaseService purchaseService;
    private final BlindBoxService blindBoxService;
    private final NotificationService notificationService;
    private final TransactionTemplate transactionTemplate;

    public RecoveryService(OrderRepository orderRepository, UserRepository userRepository,
                           TokenRepository tokenRepository, TokenLockIntentRepository tokenLockIntentRepository,
                           BlindBoxRepository blindBoxRepository, BlindBoxItemRepository blindBoxItemRepository,
                           TransferRecordRepository transferRecordRepository, ChainService chainService,
                           PurchaseService purchaseService, BlindBoxService blindBoxService,
                           NotificationService notificationService, TransactionTemplate transactionTemplate) {
        this.orderRepository = orderRepository;
        this.userRepository = userRepository;
        this.tokenRepository = tokenRepository;
        this.tokenLockIntentRepository = tokenLockIntentRepository;
        this.blindBoxRepository = blindBoxRepository;
        this.blindBoxItemRepository = blindBoxItemRepository;
        this.transferRecordRepository = transferRecordRepository;
        this.chainService = chainService;
        this.purchaseService = purchaseService;
        this.blindBoxService = blindBoxService;
        this.notificationService = notificationService;
        this.transactionTemplate = transactionTemplate;
    }

    /**
     * 恢复入口：先处理 PROCESSING 订单，再对账无对应 PROCESSING 订单的 LOCKED token。
     *
     * @return 本次成功定稿/回滚的订单数与恢复的 LOCKED 藏品数之和
     */
    public int recoverProcessingOrders() {
        int resolvedOrders = recoverOrders();
        int recoveredLocks = recoverLockedTokens();
        return resolvedOrders + recoveredLocks;
    }

    private int recoverOrders() {
        List<OrderRecord> processingOrders = orderRepository.findByStatusOrderByIdAsc(OrderStatus.PROCESSING);
        if (processingOrders.isEmpty()) {
            log.info("启动恢复：没有 PROCESSING 状态的订单需要处理");
            return 0;
        }
        log.info("启动恢复：发现 {} 笔 PROCESSING 订单，开始按链上 ownerOf 核对", processingOrders.size());
        int resolved = 0;
        for (OrderRecord order : processingOrders) {
            try {
                if (recoverOne(order)) {
                    resolved++;
                }
            } catch (Exception e) {
                // 单笔失败不影响其他订单；该订单保持 PROCESSING 等待下次恢复
                log.error("启动恢复：订单 {}（tokenId={}）处理失败，保持 PROCESSING：{}",
                        order.getId(), order.getTokenId(), e.getMessage());
            }
        }
        log.info("启动恢复完成：共 {} 笔 PROCESSING 订单，本次处理 {} 笔", processingOrders.size(), resolved);
        return resolved;
    }

    private boolean recoverOne(OrderRecord order) {
        long tokenId = order.getTokenId();
        User buyer = userRepository.findById(order.getBuyerId()).orElse(null);
        User seller = userRepository.findById(order.getSellerId()).orElse(null);
        if (buyer == null || seller == null) {
            log.error("启动恢复：订单 {} 的买家或卖家不存在，跳过", order.getId());
            return false;
        }
        String chainOwner;
        try {
            chainOwner = chainService.ownerOf(tokenId);
        } catch (RuntimeException e) {
            // 链不可达或查询被拒绝：无法判断，保持 PROCESSING，绝不猜测
            log.warn("启动恢复：订单 {} 查询链上 ownerOf({}) 失败，保持 PROCESSING：{}", order.getId(), tokenId, e.getMessage());
            return false;
        }
        boolean isBlindBox = order.getOrderType() == OrderType.BLIND_BOX;
        if (chainOwner != null && chainOwner.equalsIgnoreCase(buyer.getChainAddress())) {
            // 链上已转给买家：补定稿（txHash/blockNumber 未知，留空）
            if (isBlindBox) {
                blindBoxService.finalizeBlindBoxOrder(order.getId(), null, null);
            } else {
                purchaseService.finalizePurchase(order.getId(), null, null);
            }
            log.info("启动恢复：订单 {} 链上持有者已是买家，已补定稿入账", order.getId());
            return true;
        }
        if (chainOwner != null && chainOwner.equalsIgnoreCase(seller.getChainAddress())) {
            // 链上仍是卖家：未转出 → 退款、恢复状态、订单 FAILED
            if (isBlindBox) {
                blindBoxService.compensateBlindBoxOrder(order.getId());
            } else {
                purchaseService.compensateFail(order.getId());
            }
            log.info("启动恢复：订单 {} 链上持有者仍为卖家，已退款并置为 FAILED", order.getId());
            return true;
        }
        log.error("启动恢复：订单 {} 的链上持有者 {} 既不是买家也不是卖家，保持 PROCESSING 等待人工处理",
                order.getId(), chainOwner);
        return false;
    }

    // ------------------------------------------------------------------
    // LOCKED token 启动对账（转赠 / 盲盒入池抢占后未定稿）
    // ------------------------------------------------------------------

    /**
     * 扫描所有 LOCKED token：跳过仍对应 PROCESSING 订单的（由订单恢复处理），其余按锁定意图 + 链上 ownerOf 恢复。
     *
     * @return 本次成功恢复（定稿或回滚）的 LOCKED token 数量
     */
    public int recoverLockedTokens() {
        List<Token> lockedTokens = tokenRepository.findByStatusOrderByIdAsc(TokenStatus.LOCKED);
        if (lockedTokens.isEmpty()) {
            log.info("启动对账：没有 LOCKED 状态的藏品需要恢复");
            return 0;
        }
        log.info("启动对账：发现 {} 份 LOCKED 藏品，开始按链上 ownerOf 核对", lockedTokens.size());
        int recovered = 0;
        for (Token token : lockedTokens) {
            try {
                if (recoverLockedToken(token)) {
                    recovered++;
                }
            } catch (Exception e) {
                log.error("启动对账：token id={}（tokenId={}）恢复失败，保持 LOCKED：{}",
                        token.getId(), token.getTokenId(), e.getMessage());
            }
        }
        log.info("启动对账完成：共 {} 份 LOCKED 藏品，本次恢复 {} 份", lockedTokens.size(), recovered);
        return recovered;
    }

    private boolean recoverLockedToken(Token token) {
        Long tokenId = token.getTokenId();
        if (tokenId == null) {
            log.error("启动对账：token id={} 处于 LOCKED 但没有链上 tokenId，跳过", token.getId());
            return false;
        }
        if (orderRepository.existsByTokenIdAndStatus(tokenId, OrderStatus.PROCESSING)) {
            log.info("启动对账：tokenId={} 仍对应 PROCESSING 订单，交由订单恢复处理", tokenId);
            return false;
        }
        TokenLockIntent intent = tokenLockIntentRepository.findById(token.getId()).orElse(null);
        if (intent != null && intent.getAction() == LockAction.BOX_IN) {
            return recoverBoxLockedToken(token, intent);
        }
        return recoverGiftLockedToken(token, intent);
    }

    /** 转赠遗留 LOCKED：按链上 ownerOf 恢复为 OWNED（发送方 / 接收方）；无意图时按同一语义兜底 */
    private boolean recoverGiftLockedToken(Token token, TokenLockIntent intent) {
        long tokenId = token.getTokenId();
        Long senderId = intent != null ? intent.getSenderId() : token.getOwnerId();
        if (senderId == null || !senderId.equals(token.getOwnerId())) {
            log.error("启动对账：tokenId={} 处于 LOCKED 但当前 ownerId={} 与锁定发送方 {} 不一致，保持 LOCKED",
                    tokenId, token.getOwnerId(), senderId);
            return false;
        }
        User sender = userRepository.findById(senderId).orElse(null);
        if (sender == null) {
            log.error("启动对账：tokenId={} 的发送方 {} 不存在，保持 LOCKED", tokenId, senderId);
            return false;
        }
        String chainOwner;
        try {
            chainOwner = chainService.ownerOf(tokenId);
        } catch (RuntimeException e) {
            log.warn("启动对账：tokenId={} 查询链上 ownerOf 失败，保持 LOCKED：{}", tokenId, e.getMessage());
            return false;
        }
        if (chainOwner == null || chainOwner.isBlank()) {
            log.warn("启动对账：tokenId={} 链上 ownerOf 返回空，保持 LOCKED", tokenId);
            return false;
        }
        if (chainOwner.equalsIgnoreCase(sender.getChainAddress())) {
            // 链上仍是发送方：恢复 OWNED（持有者不变）
            transactionTemplate.executeWithoutResult(status -> {
                int restored = tokenRepository.restoreStatus(token.getId(), TokenStatus.LOCKED, senderId,
                        TokenStatus.OWNED, LocalDateTime.now());
                if (restored == 0) {
                    throw new IllegalStateException("藏品不处于 LOCKED 状态");
                }
                tokenLockIntentRepository.deleteByTokenPk(token.getId());
            });
            log.info("启动对账：tokenId={} 链上仍归发送方 {}，已恢复 OWNED", tokenId, senderId);
            return true;
        }
        // 链上已是其他地址：解析为接收方（优先意图记录的接收方，其次按链上地址查已知用户）
        User recipient = null;
        if (intent != null && intent.getRecipientId() != null) {
            recipient = userRepository.findById(intent.getRecipientId()).orElse(null);
            if (recipient != null && !chainOwner.equalsIgnoreCase(recipient.getChainAddress())) {
                recipient = null;
            }
        }
        if (recipient == null) {
            recipient = findUserByChainAddress(chainOwner);
        }
        if (recipient == null || recipient.getId().equals(senderId)) {
            log.error("启动对账：tokenId={} 的链上持有者 {} 既不是发送方也不是已知接收方，保持 LOCKED", tokenId, chainOwner);
            return false;
        }
        User finalRecipient = recipient;
        transactionTemplate.executeWithoutResult(status -> {
            LocalDateTime now = LocalDateTime.now();
            int updated = tokenRepository.transferOwnership(token.getId(), TokenStatus.LOCKED, senderId,
                    TokenStatus.OWNED, finalRecipient.getId(), now);
            if (updated == 0) {
                throw new IllegalStateException("藏品不处于 LOCKED 状态");
            }
            TransferRecord record = new TransferRecord();
            record.setTokenId(tokenId);
            record.setFromUserId(senderId);
            record.setToUserId(finalRecipient.getId());
            record.setRecordType(TransferType.GIFT);
            record.setTxHash(null);
            record.setBlockNumber(null);
            transferRecordRepository.save(record);
            tokenLockIntentRepository.deleteByTokenPk(token.getId());
            notificationService.notify(finalRecipient.getId(), "收到转赠",
                    "用户 " + sender.getNickname() + "（" + sender.getUsername() + "）向您转赠了第 " + tokenId + " 号藏品。");
            notificationService.notify(senderId, "转赠成功",
                    "您已将第 " + tokenId + " 号藏品转赠给 " + finalRecipient.getNickname() + "（" + finalRecipient.getUsername() + "）。");
        });
        log.info("启动对账：tokenId={} 链上已归接收方 {}，已按 GIFT 定稿（txHash 留空）", tokenId, finalRecipient.getId());
        return true;
    }

    /** 盲盒入池遗留 LOCKED：链上仍是创作者 → 恢复 ON_SALE；已是 platform → 定稿 IN_BLIND_BOX + 奖品记录 */
    private boolean recoverBoxLockedToken(Token token, TokenLockIntent intent) {
        long tokenId = token.getTokenId();
        Long creatorId = intent.getSenderId();
        Long platformId = intent.getRecipientId();
        if (creatorId == null || platformId == null || intent.getBoxId() == null || intent.getRarity() == null) {
            log.error("启动对账：tokenId={} 的盲盒入池锁定意图不完整，保持 LOCKED", tokenId);
            return false;
        }
        if (!creatorId.equals(token.getOwnerId())) {
            log.error("启动对账：tokenId={} 处于 LOCKED 但当前 ownerId={} 与创作者 {} 不一致，保持 LOCKED",
                    tokenId, token.getOwnerId(), creatorId);
            return false;
        }
        User creator = userRepository.findById(creatorId).orElse(null);
        User platform = userRepository.findById(platformId).orElse(null);
        if (creator == null || platform == null) {
            log.error("启动对账：tokenId={} 的创作者或平台托管账号不存在，保持 LOCKED", tokenId);
            return false;
        }
        String chainOwner;
        try {
            chainOwner = chainService.ownerOf(tokenId);
        } catch (RuntimeException e) {
            log.warn("启动对账：tokenId={} 查询链上 ownerOf 失败，保持 LOCKED：{}", tokenId, e.getMessage());
            return false;
        }
        if (chainOwner == null || chainOwner.isBlank()) {
            log.warn("启动对账：tokenId={} 链上 ownerOf 返回空，保持 LOCKED", tokenId);
            return false;
        }
        if (chainOwner.equalsIgnoreCase(creator.getChainAddress())) {
            // 链上未转出：恢复 ON_SALE
            transactionTemplate.executeWithoutResult(status -> {
                int restored = tokenRepository.restoreStatus(token.getId(), TokenStatus.LOCKED, creatorId,
                        TokenStatus.ON_SALE, LocalDateTime.now());
                if (restored == 0) {
                    throw new IllegalStateException("藏品不处于 LOCKED 状态");
                }
                tokenLockIntentRepository.deleteByTokenPk(token.getId());
            });
            log.info("启动对账：tokenId={} 盲盒入池未上链（链上仍归创作者），已恢复 ON_SALE", tokenId);
            return true;
        }
        if (chainOwner.equalsIgnoreCase(platform.getChainAddress())) {
            if (blindBoxRepository.findById(intent.getBoxId()).isEmpty()) {
                log.error("启动对账：tokenId={} 已转给平台但盲盒 {} 不存在，保持 LOCKED", tokenId, intent.getBoxId());
                return false;
            }
            transactionTemplate.executeWithoutResult(status -> {
                LocalDateTime now = LocalDateTime.now();
                if (!blindBoxItemRepository.existsByTokenId(tokenId)) {
                    BlindBoxItem item = new BlindBoxItem();
                    item.setBoxId(intent.getBoxId());
                    item.setTokenId(tokenId);
                    item.setRarity(intent.getRarity());
                    item.setStatus(BoxItemStatus.AVAILABLE);
                    item.setVersion(0);
                    blindBoxItemRepository.saveAndFlush(item);
                }
                int moved = tokenRepository.transferOwnership(token.getId(), TokenStatus.LOCKED, creatorId,
                        TokenStatus.IN_BLIND_BOX, platformId, now);
                if (moved == 0) {
                    throw new IllegalStateException("藏品不处于 LOCKED 状态");
                }
                TransferRecord record = new TransferRecord();
                record.setTokenId(tokenId);
                record.setFromUserId(creatorId);
                record.setToUserId(platformId);
                record.setRecordType(TransferType.BLIND_BOX_IN);
                record.setTxHash(null);
                record.setBlockNumber(null);
                transferRecordRepository.save(record);
                tokenLockIntentRepository.deleteByTokenPk(token.getId());
            });
            log.info("启动对账：tokenId={} 盲盒入池已转给平台，已定稿 IN_BLIND_BOX（txHash 留空）", tokenId);
            return true;
        }
        log.error("启动对账：tokenId={} 的链上持有者 {} 既不是创作者也不是平台，保持 LOCKED", tokenId, chainOwner);
        return false;
    }

    private User findUserByChainAddress(String address) {
        User exact = userRepository.findByChainAddress(address).orElse(null);
        if (exact != null) {
            return exact;
        }
        return userRepository.findByChainAddress(address.toLowerCase(Locale.ROOT)).orElse(null);
    }
}
