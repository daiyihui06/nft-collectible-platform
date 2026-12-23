package com.nft.platform.service;

import com.nft.platform.chain.ChainRevertException;
import com.nft.platform.chain.ChainService;
import com.nft.platform.chain.ChainTxResult;
import com.nft.platform.chain.ChainUnavailableException;
import com.nft.platform.common.BusinessException;
import com.nft.platform.domain.BoxItemStatus;
import com.nft.platform.domain.BoxStatus;
import com.nft.platform.domain.KycStatus;
import com.nft.platform.domain.LockAction;
import com.nft.platform.domain.OrderStatus;
import com.nft.platform.domain.OrderType;
import com.nft.platform.domain.Rarity;
import com.nft.platform.domain.ReviewStatus;
import com.nft.platform.domain.TokenStatus;
import com.nft.platform.domain.TransferType;
import com.nft.platform.dto.BlindBoxDtos.AddItemsRequest;
import com.nft.platform.dto.BlindBoxDtos.BoxDetailView;
import com.nft.platform.dto.BlindBoxDtos.BoxItemView;
import com.nft.platform.dto.BlindBoxDtos.BoxView;
import com.nft.platform.dto.BlindBoxDtos.CreateBoxRequest;
import com.nft.platform.dto.BlindBoxDtos.DrawResponse;
import com.nft.platform.dto.BlindBoxDtos.ItemSpec;
import com.nft.platform.dto.BlindBoxDtos.RarityPool;
import com.nft.platform.entity.BlindBox;
import com.nft.platform.entity.BlindBoxItem;
import com.nft.platform.entity.OrderRecord;
import com.nft.platform.entity.Series;
import com.nft.platform.entity.Token;
import com.nft.platform.entity.TokenLockIntent;
import com.nft.platform.entity.TransferRecord;
import com.nft.platform.entity.User;
import com.nft.platform.repository.BlindBoxItemRepository;
import com.nft.platform.repository.BlindBoxRepository;
import com.nft.platform.repository.OrderRepository;
import com.nft.platform.repository.SeriesRepository;
import com.nft.platform.repository.TokenLockIntentRepository;
import com.nft.platform.repository.TokenRepository;
import com.nft.platform.repository.TransferRecordRepository;
import com.nft.platform.repository.UserRepository;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * 盲盒服务：管理员建活动 → 选 ON_SALE 的 token 入池（逐件用创作者私钥链上转给 platform 托管）→ 激活 → 用户抽取。
 *
 * <p>盲盒入池（并发一致性修复后顺序）：先整批预校验 → 每件在独立短事务内条件更新抢占 ON_SALE→LOCKED
 * （状态 + version + 持有者匹配）并写入锁定意图 → 抢占成功才在事务外调链 transfer（创作者→platform）→
 * 链上成功后该件独立落库（blind_box_items AVAILABLE、token IN_BLIND_BOX 且 owner=platform、写 BLIND_BOX_IN 记录）；
 * 后续件失败不回滚已成功件，活动保持 DRAFT 可继续入池，接口明确报错列出失败件与已成功件；
 * 链上明确失败恢复 ON_SALE，结果未知保持 LOCKED 等待启动对账。</p>
 *
 * <p>抽取顺序（写死）：
 * <ol>
 *   <li>校验余额与实名；</li>
 *   <li>事务内对奖池 AVAILABLE 行加悲观写锁（同一活动的并发抽取串行化）→ 随机选一件并条件更新抢占为 DRAWN →
 *       条件扣减买家余额（冻结）→ 建 PROCESSING 订单（按首购分账：创作者 95%、平台 5%，不另收版税）；</li>
 *   <li>用 platform 私钥链上 transfer 给买家；</li>
 *   <li>成功：定稿分账、token 改 OWNED、订单 COMPLETED、写流转记录与通知、剩余为 0 时活动自动 ENDED；</li>
 *   <li>失败：退款并把奖品恢复 AVAILABLE；结果未知时先查链，查不到则保持 PROCESSING 等恢复对账，绝不盲目重发。</li>
 * </ol>
 * </p>
 */
@Service
public class BlindBoxService {

    private final BlindBoxRepository blindBoxRepository;
    private final BlindBoxItemRepository blindBoxItemRepository;
    private final TokenRepository tokenRepository;
    private final SeriesRepository seriesRepository;
    private final UserRepository userRepository;
    private final OrderRepository orderRepository;
    private final TransferRecordRepository transferRecordRepository;
    private final TokenLockIntentRepository tokenLockIntentRepository;
    private final ChainService chainService;
    private final WalletService walletService;
    private final UserService userService;
    private final NotificationService notificationService;
    private final TransactionTemplate transactionTemplate;
    private final SecureRandom secureRandom = new SecureRandom();

    public BlindBoxService(BlindBoxRepository blindBoxRepository, BlindBoxItemRepository blindBoxItemRepository,
                           TokenRepository tokenRepository, SeriesRepository seriesRepository,
                           UserRepository userRepository, OrderRepository orderRepository,
                           TransferRecordRepository transferRecordRepository,
                           TokenLockIntentRepository tokenLockIntentRepository, ChainService chainService,
                           WalletService walletService, UserService userService,
                           NotificationService notificationService, TransactionTemplate transactionTemplate) {
        this.blindBoxRepository = blindBoxRepository;
        this.blindBoxItemRepository = blindBoxItemRepository;
        this.tokenRepository = tokenRepository;
        this.seriesRepository = seriesRepository;
        this.userRepository = userRepository;
        this.orderRepository = orderRepository;
        this.transferRecordRepository = transferRecordRepository;
        this.tokenLockIntentRepository = tokenLockIntentRepository;
        this.chainService = chainService;
        this.walletService = walletService;
        this.userService = userService;
        this.notificationService = notificationService;
        this.transactionTemplate = transactionTemplate;
    }

    private enum OwnershipProbe {BUYER, PLATFORM, UNKNOWN}

    private record ItemPlan(Long tokenPk, long onChainTokenId, Long creatorId, Rarity rarity, String creatorPrivateKey,
                            int version, String creatorAddress) {
    }

    private record DrawContext(boolean soldOut, Long orderId, Long boxId, long onChainTokenId, Long buyerId,
                               String buyerAddress, Long platformId, String platformAddress) {
        static DrawContext empty() {
            return new DrawContext(true, null, null, 0L, null, null, null, null);
        }
    }

    // ------------------------------------------------------------------
    // 管理员：建活动 / 入池 / 激活
    // ------------------------------------------------------------------

    @Transactional
    public BoxView createBox(CreateBoxRequest request) {
        if (request.priceCents() == null || request.priceCents() <= 0) {
            throw BusinessException.badRequest("VALIDATION_ERROR", "抽取价格必须大于 0（单位：分）");
        }
        BlindBox box = new BlindBox();
        box.setName(request.name().trim());
        box.setPriceCents(request.priceCents());
        box.setStatus(BoxStatus.DRAFT);
        box = blindBoxRepository.save(box);
        return toBoxView(box);
    }

    /**
     * 批量入池（并发一致性修复后）：
     * <ol>
     *   <li>整批预校验（token 存在且 ON_SALE、未入池、系列已审核、创作者密钥可解密），不做任何链上动作；</li>
     *   <li>逐件独立处理：先在短事务内条件更新抢占 ON_SALE→LOCKED（状态 + version + 持有者匹配）并写锁定意图，
     *       抢占成功才用创作者私钥调链 transfer 给 platform（链调用不包在数据库事务里）；</li>
     *   <li>链上成功：该件独立事务落 blind_box_items(AVAILABLE)、token LOCKED→IN_BLIND_BOX 且 owner=platform、
     *       写 BLIND_BOX_IN 流转记录、删除锁定意图；</li>
     *   <li>链上明确拒绝：恢复 ON_SALE；链不可用先查 ownerOf：已转 platform 则按成功落库（txHash 为空不伪造），
     *       仍是创作者则恢复 ON_SALE；结果未知保持 LOCKED 并报错，由启动对账按 ownerOf 恢复；</li>
     *   <li>后续件失败不回滚已成功件：活动保持 DRAFT 可继续入池或直接激活已入池的件；只要有失败件就抛
     *       BLIND_BOX_ADD_ITEMS_FAILED，错误信息逐条列出失败件与已成功件。</li>
     * </ol>
     */
    public BoxDetailView addItems(Long boxId, AddItemsRequest request) {
        User platform = userService.platformAccount();
        BlindBox box = blindBoxRepository.findById(boxId)
                .orElseThrow(() -> BusinessException.notFound("BOX_NOT_FOUND", "盲盒不存在"));
        if (box.getStatus() != BoxStatus.DRAFT) {
            throw BusinessException.conflict("BOX_NOT_DRAFT", "仅草稿状态（DRAFT）的盲盒可以入池");
        }
        List<ItemSpec> items = request.items();
        if (items == null || items.isEmpty()) {
            throw BusinessException.badRequest("VALIDATION_ERROR", "入池列表不能为空");
        }

        // 整批预校验：此时还没有任何链上动作，失败不影响链上与数据库状态
        Set<Long> seen = new HashSet<>();
        List<ItemPlan> plans = new ArrayList<>();
        for (ItemSpec spec : items) {
            if (spec.tokenId() == null || spec.rarity() == null) {
                throw BusinessException.badRequest("VALIDATION_ERROR", "tokenId 与 rarity 不能为空");
            }
            if (!seen.add(spec.tokenId())) {
                throw BusinessException.badRequest("VALIDATION_ERROR", "同一请求中 tokenId 重复: " + spec.tokenId());
            }
            Token token = tokenRepository.findByTokenId(spec.tokenId())
                    .orElseThrow(() -> BusinessException.notFound("TOKEN_NOT_FOUND", "藏品不存在: tokenId=" + spec.tokenId()));
            if (token.getStatus() != TokenStatus.ON_SALE) {
                throw BusinessException.conflict("TOKEN_NOT_ON_SALE",
                        "仅 ON_SALE 状态的藏品可以入池（tokenId=" + spec.tokenId() + " 当前状态 " + token.getStatus() + "）");
            }
            if (blindBoxItemRepository.existsByTokenId(spec.tokenId())) {
                throw BusinessException.conflict("TOKEN_ALREADY_IN_BOX", "藏品已进入盲盒奖池: tokenId=" + spec.tokenId());
            }
            Series series = seriesRepository.findById(token.getSeriesId())
                    .orElseThrow(() -> BusinessException.notFound("SERIES_NOT_FOUND", "藏品所属系列不存在"));
            if (series.getReviewStatus() != ReviewStatus.APPROVED) {
                throw BusinessException.conflict("SERIES_NOT_APPROVED", "系列未通过审核，不可入池: tokenId=" + spec.tokenId());
            }
            User creator = userRepository.findById(token.getOwnerId())
                    .orElseThrow(() -> new IllegalStateException("藏品持有者不存在"));
            String creatorKey;
            try {
                creatorKey = walletService.decryptPrivateKey(creator);
            } catch (RuntimeException e) {
                throw BusinessException.badGateway("CREATOR_SIGNING_KEY_UNAVAILABLE",
                        "创作者签名密钥不可用，无法入池：tokenId=" + spec.tokenId());
            }
            plans.add(new ItemPlan(token.getId(), spec.tokenId(), creator.getId(), spec.rarity(),
                    creatorKey, token.getVersion(), creator.getChainAddress()));
        }

        List<String> succeeded = new ArrayList<>();
        List<String> failed = new ArrayList<>();
        boolean anyUnknownOrUnavailable = false;
        boolean anyChainRejected = false;
        int index = 0;
        for (ItemPlan plan : plans) {
            index++;
            // 1) 短事务条件抢占：ON_SALE -> LOCKED（状态 + version + 持有者匹配），并写锁定意图；
            //    抢占失败说明已被并发购买/入池或状态变化，不调链、不改库
            Boolean claimed = transactionTemplate.execute(status -> {
                LocalDateTime now = LocalDateTime.now();
                int locked = tokenRepository.lockToken(plan.tokenPk(), TokenStatus.ON_SALE, plan.version(),
                        plan.creatorId(), TokenStatus.LOCKED, now);
                if (locked == 0) {
                    return false;
                }
                TokenLockIntent intent = new TokenLockIntent();
                intent.setTokenPk(plan.tokenPk());
                intent.setAction(LockAction.BOX_IN);
                intent.setSenderId(plan.creatorId());
                intent.setRecipientId(platform.getId());
                intent.setBoxId(boxId);
                intent.setRarity(plan.rarity());
                intent.setCreatedAt(now);
                tokenLockIntentRepository.saveAndFlush(intent);
                return true;
            });
            if (!Boolean.TRUE.equals(claimed)) {
                failed.add("第 " + index + "/" + plans.size() + " 件（tokenId=" + plan.onChainTokenId()
                        + "）抢占失败：藏品已被购买、入池或状态已变化，未发起链上转移");
                continue;
            }

            // 2) 链上转移（不在数据库事务内）
            String txHash = null;
            Long blockNumber = null;
            boolean chainMovedToPlatform = false;
            try {
                ChainTxResult result = chainService.transfer(plan.creatorPrivateKey(), plan.onChainTokenId(),
                        platform.getChainAddress());
                txHash = result.txHash();
                blockNumber = result.blockNumber();
                chainMovedToPlatform = true;
            } catch (ChainRevertException e) {
                // 链上明确拒绝：恢复 ON_SALE
                if (restoreBoxLock(plan, TokenStatus.ON_SALE)) {
                    failed.add("第 " + index + "/" + plans.size() + " 件（tokenId=" + plan.onChainTokenId()
                            + "）链上转移被拒绝，已恢复 ON_SALE：" + e.getMessage());
                } else {
                    anyUnknownOrUnavailable = true;
                    failed.add("第 " + index + "/" + plans.size() + " 件（tokenId=" + plan.onChainTokenId()
                            + "）链上转移被拒绝，但恢复 ON_SALE 失败，藏品保持 LOCKED 等待对账：" + e.getMessage());
                }
                anyChainRejected = true;
                continue;
            } catch (ChainUnavailableException e) {
                // 结果未知：先查链上 ownerOf，绝不盲目重发
                String chainOwner;
                try {
                    chainOwner = chainService.ownerOf(plan.onChainTokenId());
                } catch (RuntimeException probeError) {
                    chainOwner = null;
                }
                if (chainOwner != null && chainOwner.equalsIgnoreCase(platform.getChainAddress())) {
                    // 链上其实已转给 platform：按成功落库（txHash 未知留空，不伪造）
                    txHash = null;
                    blockNumber = null;
                    chainMovedToPlatform = true;
                } else if (chainOwner != null && chainOwner.equalsIgnoreCase(plan.creatorAddress())) {
                    // 确认链上仍是创作者：恢复 ON_SALE
                    if (restoreBoxLock(plan, TokenStatus.ON_SALE)) {
                        failed.add("第 " + index + "/" + plans.size() + " 件（tokenId=" + plan.onChainTokenId()
                                + "）链不可用且链上仍归创作者，已恢复 ON_SALE：" + e.getMessage());
                    } else {
                        anyUnknownOrUnavailable = true;
                        failed.add("第 " + index + "/" + plans.size() + " 件（tokenId=" + plan.onChainTokenId()
                                + "）链不可用，恢复 ON_SALE 失败，藏品保持 LOCKED 等待对账：" + e.getMessage());
                    }
                    anyUnknownOrUnavailable = true;
                    continue;
                } else {
                    // 结果未知：保持 LOCKED，保留锁定意图供启动对账
                    anyUnknownOrUnavailable = true;
                    failed.add("第 " + index + "/" + plans.size() + " 件（tokenId=" + plan.onChainTokenId()
                            + "）链上结果未知，藏品保持 LOCKED 等待启动对账：" + e.getMessage());
                    continue;
                }
            } catch (RuntimeException e) {
                // 非预期链调用异常：结果未知，保持 LOCKED 供对账，不猜测
                anyUnknownOrUnavailable = true;
                failed.add("第 " + index + "/" + plans.size() + " 件（tokenId=" + plan.onChainTokenId()
                        + "）链上调用异常、结果未知，藏品保持 LOCKED 等待启动对账：" + e.getMessage());
                continue;
            }
            if (!chainMovedToPlatform) {
                continue;
            }

            // 3) 链上成功：该件独立事务落库（不影响本批其他件）
            final String finalTxHash = txHash;
            final Long finalBlockNumber = blockNumber;
            try {
                transactionTemplate.executeWithoutResult(status -> {
                    LocalDateTime now = LocalDateTime.now();
                    BlindBoxItem item = new BlindBoxItem();
                    item.setBoxId(boxId);
                    item.setTokenId(plan.onChainTokenId());
                    item.setRarity(plan.rarity());
                    item.setStatus(BoxItemStatus.AVAILABLE);
                    item.setVersion(0);
                    blindBoxItemRepository.saveAndFlush(item);

                    int moved = tokenRepository.transferOwnership(plan.tokenPk(), TokenStatus.LOCKED, plan.creatorId(),
                            TokenStatus.IN_BLIND_BOX, platform.getId(), now);
                    if (moved == 0) {
                        throw new IllegalStateException("藏品不处于 LOCKED 状态，无法入池");
                    }
                    TransferRecord record = new TransferRecord();
                    record.setTokenId(plan.onChainTokenId());
                    record.setFromUserId(plan.creatorId());
                    record.setToUserId(platform.getId());
                    record.setRecordType(TransferType.BLIND_BOX_IN);
                    record.setTxHash(finalTxHash);
                    record.setBlockNumber(finalBlockNumber);
                    transferRecordRepository.save(record);
                    tokenLockIntentRepository.deleteByTokenPk(plan.tokenPk());
                });
                succeeded.add("tokenId=" + plan.onChainTokenId()
                        + (txHash == null ? "（txHash 未知，已按链上 ownerOf 核对）" : "（txHash=" + txHash + "）"));
            } catch (RuntimeException e) {
                // 链上已转移但本地落库失败：保持 LOCKED + 锁定意图，由启动对账按 ownerOf 补记
                anyUnknownOrUnavailable = true;
                failed.add("第 " + index + "/" + plans.size() + " 件（tokenId=" + plan.onChainTokenId()
                        + "）已完成链上转移但本地落库失败，藏品保持 LOCKED 等待启动对账：" + e.getMessage());
            }
        }

        if (!failed.isEmpty()) {
            HttpStatus httpStatus = anyUnknownOrUnavailable ? HttpStatus.SERVICE_UNAVAILABLE
                    : (anyChainRejected ? HttpStatus.BAD_GATEWAY : HttpStatus.CONFLICT);
            StringBuilder message = new StringBuilder("盲盒入池失败：共 ").append(plans.size()).append(" 件，成功 ")
                    .append(succeeded.size()).append(" 件，失败 ").append(failed.size()).append(" 件。");
            if (!succeeded.isEmpty()) {
                message.append("已成功入池的藏品已保留（不回滚，活动保持 DRAFT 可继续入池）：")
                        .append(String.join("；", succeeded)).append("。");
            }
            message.append("失败明细：").append(String.join("；", failed)).append("。");
            throw new BusinessException(httpStatus, "BLIND_BOX_ADD_ITEMS_FAILED", message.toString());
        }
        BlindBox currentBox = blindBoxRepository.findById(boxId)
                .orElseThrow(() -> BusinessException.notFound("BOX_NOT_FOUND", "盲盒不存在"));
        return toDetail(currentBox);
    }

    /** 入池失败回滚某一件：LOCKED -> restoredStatus（保持创作者持有）并删除锁定意图；失败返回 false（保持 LOCKED 供对账） */
    private boolean restoreBoxLock(ItemPlan plan, TokenStatus restoredStatus) {
        try {
            transactionTemplate.executeWithoutResult(status -> {
                int restored = tokenRepository.restoreStatus(plan.tokenPk(), TokenStatus.LOCKED, plan.creatorId(),
                        restoredStatus, LocalDateTime.now());
                if (restored == 0) {
                    throw new IllegalStateException("藏品不处于 LOCKED 状态");
                }
                tokenLockIntentRepository.deleteByTokenPk(plan.tokenPk());
            });
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** 激活活动：仅 DRAFT 且奖池非空可激活 */
    @Transactional
    public BoxDetailView activate(Long boxId) {
        BlindBox box = blindBoxRepository.findById(boxId)
                .orElseThrow(() -> BusinessException.notFound("BOX_NOT_FOUND", "盲盒不存在"));
        if (box.getStatus() != BoxStatus.DRAFT) {
            throw BusinessException.conflict("BOX_NOT_DRAFT", "仅草稿状态（DRAFT）的盲盒可以激活，当前状态：" + box.getStatus());
        }
        long total = blindBoxItemRepository.countByBoxId(boxId);
        long available = blindBoxItemRepository.countByBoxIdAndStatus(boxId, BoxItemStatus.AVAILABLE);
        if (total == 0 || available == 0) {
            throw BusinessException.conflict("BOX_EMPTY", "奖池为空，无法激活");
        }
        box.setStatus(BoxStatus.ACTIVE);
        blindBoxRepository.save(box);
        return toDetail(box);
    }

    // ------------------------------------------------------------------
    // 公开查询
    // ------------------------------------------------------------------

    /** 公开列表：进行中与已结束的盲盒（草稿不对外） */
    @Transactional(readOnly = true)
    public List<BoxView> listBoxes() {
        return blindBoxRepository.findByStatusInOrderByIdDesc(List.of(BoxStatus.ACTIVE, BoxStatus.ENDED)).stream()
                .map(this::toBoxView)
                .toList();
    }

    /** 公开详情：奖池构成与剩余份数公开；草稿不对外 */
    @Transactional(readOnly = true)
    public BoxDetailView getBoxDetail(Long boxId) {
        BlindBox box = blindBoxRepository.findById(boxId)
                .filter(b -> b.getStatus() != BoxStatus.DRAFT)
                .orElseThrow(() -> BusinessException.notFound("BOX_NOT_FOUND", "盲盒不存在"));
        return toDetail(box);
    }

    private BoxView toBoxView(BlindBox box) {
        long total = blindBoxItemRepository.countByBoxId(box.getId());
        long remaining = blindBoxItemRepository.countByBoxIdAndStatus(box.getId(), BoxItemStatus.AVAILABLE);
        return new BoxView(box.getId(), box.getName(), box.getPriceCents(), box.getStatus(), total, remaining, box.getCreatedAt());
    }

    private BoxDetailView toDetail(BlindBox box) {
        List<BlindBoxItem> items = blindBoxItemRepository.findByBoxIdOrderByIdAsc(box.getId());
        List<BoxItemView> itemViews = items.stream()
                .map(i -> new BoxItemView(i.getTokenId(), i.getRarity(), i.getStatus()))
                .toList();
        List<RarityPool> pool = new ArrayList<>();
        long total = items.size();
        long remaining = 0L;
        for (Rarity rarity : Rarity.values()) {
            long rarityTotal = items.stream().filter(i -> i.getRarity() == rarity).count();
            long rarityRemaining = items.stream()
                    .filter(i -> i.getRarity() == rarity && i.getStatus() == BoxItemStatus.AVAILABLE).count();
            if (rarityTotal > 0) {
                pool.add(new RarityPool(rarity, rarityTotal, rarityRemaining));
            }
            remaining += rarityRemaining;
        }
        return new BoxDetailView(box.getId(), box.getName(), box.getPriceCents(), box.getStatus(),
                total, remaining, pool, itemViews, box.getCreatedAt());
    }

    // ------------------------------------------------------------------
    // 用户抽取
    // ------------------------------------------------------------------

    public DrawResponse draw(Long userId, Long boxId, String idempotencyKey) {
        // 第 1 步：校验实名与账号状态（余额在事务内校验并冻结）
        userService.requireKycApproved(userId);
        String key = (idempotencyKey == null || idempotencyKey.isBlank())
                ? "blindbox-draw:" + boxId + ":" + UUID.randomUUID() : idempotencyKey.trim();
        if (orderRepository.existsByIdempotencyKey(key)) {
            throw BusinessException.conflict("DUPLICATE_IDEMPOTENCY_KEY", "该幂等键已被使用，请勿重复提交");
        }

        // 第 2 步：事务内随机选一件、抢占为 DRAWN、冻结买家款项、建 PROCESSING 订单
        DrawContext context = transactionTemplate.execute(status -> lockItemAndCreateOrder(userId, boxId, key));
        if (context == null) {
            throw new IllegalStateException("盲盒抽取失败");
        }
        if (context.soldOut()) {
            throw BusinessException.conflict("BOX_SOLD_OUT", "奖池已被抽空，活动已结束");
        }

        // 第 3 步：用 platform 私钥链上转给买家。
        // 私钥解密纳入补偿范围：解密失败时尚未发出任何链上交易，直接按链失败同一路径补偿
        // （退款、奖品恢复 AVAILABLE、订单 FAILED）并明确报错，避免款项冻结到重启。
        String platformPrivateKey;
        try {
            platformPrivateKey = walletService.decryptPrivateKey(userService.platformAccount());
        } catch (RuntimeException e) {
            compensateBlindBoxOrder(context.orderId());
            throw BusinessException.badGateway("PLATFORM_SIGNING_KEY_UNAVAILABLE",
                    "平台签名密钥不可用，盲盒抽取失败，款项已退回，奖品已放回奖池");
        }

        String txHash = null;
        Long blockNumber = null;
        try {
            ChainTxResult result = chainService.transfer(platformPrivateKey, context.onChainTokenId(), context.buyerAddress());
            txHash = result.txHash();
            blockNumber = result.blockNumber();
        } catch (ChainRevertException e) {
            compensateBlindBoxOrder(context.orderId());
            throw BusinessException.conflict("CHAIN_TRANSFER_REJECTED", "链上转移被拒绝，盲盒抽取失败，款项已退回：" + e.getMessage());
        } catch (ChainUnavailableException e) {
            // 结果未知：先查链上 ownerOf，绝不盲目重发 transfer
            OwnershipProbe probe = probeOwner(context.onChainTokenId(), context.buyerAddress(), context.platformAddress());
            if (probe == OwnershipProbe.BUYER) {
                txHash = null;
                blockNumber = null;
            } else if (probe == OwnershipProbe.PLATFORM) {
                compensateBlindBoxOrder(context.orderId());
                throw BusinessException.serviceUnavailable("CHAIN_UNAVAILABLE", "链节点不可用，盲盒抽取失败，款项已退回，奖品已放回奖池");
            } else {
                throw BusinessException.serviceUnavailable("CHAIN_STATUS_UNKNOWN",
                        "链上结果未知，订单保持处理中且款项冻结，系统将在恢复对账时自动处理");
            }
        }

        // 第 4 步：定稿
        finalizeBlindBoxOrder(context.orderId(), txHash, blockNumber);

        OrderRecord order = orderRepository.findById(context.orderId())
                .orElseThrow(() -> new IllegalStateException("订单不存在"));
        Token token = tokenRepository.findByTokenId(order.getTokenId())
                .orElseThrow(() -> new IllegalStateException("藏品不存在"));
        Series series = seriesRepository.findById(token.getSeriesId())
                .orElseThrow(() -> new IllegalStateException("系列不存在"));
        BlindBoxItem item = blindBoxItemRepository.findByTokenId(order.getTokenId())
                .orElseThrow(() -> new IllegalStateException("盲盒奖品记录不存在"));
        long remaining = blindBoxItemRepository.countByBoxIdAndStatus(boxId, BoxItemStatus.AVAILABLE);
        BoxStatus boxStatus = blindBoxRepository.findById(boxId).map(BlindBox::getStatus).orElse(BoxStatus.ENDED);

        return new DrawResponse(order.getId(), boxId, order.getTokenId(), series.getId(), series.getName(),
                series.getImageCid(), item.getRarity(), order.getAmountCents(), order.getFeeCents(),
                order.getRoyaltyCents(), order.getSellerIncomeCents(), order.getStatus(),
                order.getTxHash(), order.getBlockNumber(), remaining, boxStatus);
    }

    /**
     * 抽取第 2 步事务：悲观锁定奖池可用奖品 → 随机选择 → 条件抢占 DRAWN → 扣款冻结 → 建 PROCESSING 订单。
     * 若奖池为空，则把活动置为 ENDED（本事务提交）并返回 empty 标记，由调用方返回 409。
     */
    private DrawContext lockItemAndCreateOrder(Long userId, Long boxId, String idempotencyKey) {
        User buyer = userRepository.findById(userId)
                .orElseThrow(() -> BusinessException.unauthorized("UNAUTHENTICATED", "用户不存在"));
        if (buyer.isDisabled()) {
            throw BusinessException.forbidden("ACCOUNT_DISABLED", "账号已被禁用");
        }
        if (buyer.getKycStatus() != KycStatus.APPROVED) {
            throw BusinessException.forbidden("KYC_REQUIRED", "需先完成实名认证");
        }
        BlindBox box = blindBoxRepository.findById(boxId)
                .orElseThrow(() -> BusinessException.notFound("BOX_NOT_FOUND", "盲盒不存在"));
        if (box.getStatus() == BoxStatus.ENDED) {
            throw BusinessException.conflict("BOX_ENDED", "盲盒已抽完结束");
        }
        if (box.getStatus() != BoxStatus.ACTIVE) {
            throw BusinessException.conflict("BOX_NOT_ACTIVE", "盲盒尚未开始");
        }
        long priceCents = box.getPriceCents();
        if (buyer.getBalanceCents() < priceCents) {
            throw BusinessException.badRequest("INSUFFICIENT_BALANCE", "余额不足");
        }
        String buyerAddress = buyer.getChainAddress();
        User platform = userService.platformAccount();
        Long platformId = platform.getId();
        String platformAddress = platform.getChainAddress();

        // 1) 悲观写锁读取当前全部 AVAILABLE 奖品：同一活动的并发抽取在此串行化（当前读，能看到别人已提交的抽取结果）
        List<BlindBoxItem> available = blindBoxItemRepository.lockAvailable(boxId, BoxItemStatus.AVAILABLE);
        if (available.isEmpty()) {
            // 奖池已空：活动自动 ENDED；本事务只提交这一状态变更（未扣款）
            blindBoxRepository.markEndedIfActive(boxId);
            return DrawContext.empty();
        }

        // 2) 在锁保护下随机选一件，并记录抢占所需的版本号（后续 @Modifying 更新会清空持久化上下文）
        BlindBoxItem chosen = available.get(secureRandom.nextInt(available.size()));
        Long itemId = chosen.getId();
        int itemVersion = chosen.getVersion();
        long onChainTokenId = chosen.getTokenId();

        Token token = tokenRepository.findByTokenId(onChainTokenId)
                .orElseThrow(() -> new IllegalStateException("盲盒奖品对应的藏品不存在"));
        if (token.getStatus() != TokenStatus.IN_BLIND_BOX || !token.getOwnerId().equals(platformId)) {
            throw new IllegalStateException("盲盒奖品状态异常：tokenId=" + onChainTokenId + " status=" + token.getStatus());
        }
        Series series = seriesRepository.findById(token.getSeriesId())
                .orElseThrow(() -> new IllegalStateException("盲盒奖品所属系列不存在"));
        Long creatorId = series.getCreatorId();
        LocalDateTime now = LocalDateTime.now();

        // 3) 条件扣减买家余额（冻结）
        int debited = userRepository.debit(userId, priceCents);
        if (debited == 0) {
            throw BusinessException.badRequest("INSUFFICIENT_BALANCE", "余额不足");
        }

        // 4) 条件更新抢占奖品：AVAILABLE -> DRAWN（状态 + version 同时匹配）
        int marked = blindBoxItemRepository.markDrawn(itemId, BoxItemStatus.AVAILABLE, itemVersion,
                BoxItemStatus.DRAWN, userId, now);
        if (marked == 0) {
            throw new IllegalStateException("抢占盲盒奖品失败（并发冲突）");
        }

        // 5) 建 PROCESSING 订单：按首购分账，创作者 95%、平台 5%，不另收版税；卖家记为平台托管账号
        SettlementCalculator.Split split = SettlementCalculator.blindBox(priceCents);
        OrderRecord order = new OrderRecord();
        order.setOrderType(OrderType.BLIND_BOX);
        order.setBuyerId(userId);
        order.setSellerId(platformId);
        order.setTokenId(onChainTokenId);
        order.setAmountCents(priceCents);
        order.setFeeCents(split.feeCents());
        order.setRoyaltyCents(split.royaltyCents());
        order.setSellerIncomeCents(split.sellerIncomeCents());
        order.setStatus(OrderStatus.PROCESSING);
        order.setIdempotencyKey(idempotencyKey);
        try {
            order = orderRepository.saveAndFlush(order);
        } catch (DataIntegrityViolationException e) {
            throw BusinessException.conflict("DUPLICATE_IDEMPOTENCY_KEY", "该幂等键已被使用，请勿重复提交");
        }
        return new DrawContext(false, order.getId(), boxId, onChainTokenId, userId, buyerAddress, platformId, platformAddress);
    }

    /**
     * 第 4 步定稿（链上成功后调用；启动恢复也会调用）：
     * 订单 COMPLETED（写真实 txHash/blockNumber，可为 null 但绝不伪造）→ token IN_BLIND_BOX → OWNED（owner=买家）
     * → 创作者 95% / 平台 5% 入账 → 写 BLIND_BOX_DRAW 流转记录 → 剩余为 0 时活动自动 ENDED → 通知。
     */
    public void finalizeBlindBoxOrder(Long orderId, String txHash, Long blockNumber) {
        transactionTemplate.executeWithoutResult(status -> {
            OrderRecord order = orderRepository.findById(orderId)
                    .orElseThrow(() -> new IllegalStateException("订单不存在: " + orderId));
            if (order.getStatus() != OrderStatus.PROCESSING) {
                return; // 幂等
            }
            if (order.getOrderType() != OrderType.BLIND_BOX) {
                throw new IllegalStateException("非盲盒订单: " + orderId);
            }
            long onChainTokenId = order.getTokenId();
            Long buyerId = order.getBuyerId();
            Long platformId = order.getSellerId();
            long amountCents = order.getAmountCents();
            long feeCents = order.getFeeCents();
            long royaltyCents = order.getRoyaltyCents();
            long sellerIncomeCents = order.getSellerIncomeCents();

            Token token = tokenRepository.findByTokenId(onChainTokenId)
                    .orElseThrow(() -> new IllegalStateException("藏品不存在: " + onChainTokenId));
            Series series = seriesRepository.findById(token.getSeriesId())
                    .orElseThrow(() -> new IllegalStateException("系列不存在"));
            BlindBoxItem item = blindBoxItemRepository.findByTokenId(onChainTokenId)
                    .orElseThrow(() -> new IllegalStateException("盲盒奖品记录不存在: " + onChainTokenId));
            Long tokenPk = token.getId();
            Long creatorId = series.getCreatorId();
            String seriesName = series.getName();
            Long boxId = item.getBoxId();

            SettlementCalculator.Split split = new SettlementCalculator.Split(amountCents, feeCents, royaltyCents, sellerIncomeCents);
            SettlementCalculator.Payouts payouts = SettlementCalculator.payouts(OrderType.BLIND_BOX, split, false);
            LocalDateTime now = LocalDateTime.now();

            int orderUpdated = orderRepository.completeWithTx(orderId, OrderStatus.PROCESSING, OrderStatus.COMPLETED,
                    txHash, blockNumber, now);
            if (orderUpdated == 0) {
                return;
            }
            // 平台托管持有的 token 转给买家
            int tokenUpdated = tokenRepository.transferOwnership(tokenPk, TokenStatus.IN_BLIND_BOX, platformId,
                    TokenStatus.OWNED, buyerId, now);
            if (tokenUpdated == 0) {
                throw new IllegalStateException("盲盒订单 " + orderId + " 定稿失败：token 不处于 IN_BLIND_BOX 状态");
            }
            // 创作者 95%（creatorCents），平台 5%（platformCents）；不另收版税
            if (payouts.creatorCents() > 0) {
                userRepository.credit(creatorId, payouts.creatorCents());
            }
            if (payouts.platformCents() > 0) {
                userRepository.credit(platformId, payouts.platformCents());
            }
            TransferRecord record = new TransferRecord();
            record.setTokenId(onChainTokenId);
            record.setFromUserId(platformId);
            record.setToUserId(buyerId);
            record.setRecordType(TransferType.BLIND_BOX_DRAW);
            record.setTxHash(txHash);
            record.setBlockNumber(blockNumber);
            transferRecordRepository.save(record);

            // 奖池抽空：活动自动 ENDED
            if (blindBoxItemRepository.countByBoxIdAndStatus(boxId, BoxItemStatus.AVAILABLE) == 0) {
                blindBoxRepository.markEndedIfActive(boxId);
            }
            notificationService.notify(buyerId, "盲盒抽中藏品",
                    "您在盲盒活动中抽中了《" + seriesName + "》第 " + onChainTokenId + " 号藏品，成交金额 "
                            + ViewMapper.formatYuan(amountCents) + " 测试币。");
            notificationService.notify(creatorId, "藏品通过盲盒售出",
                    "您的藏品《" + seriesName + "》第 " + onChainTokenId + " 号已通过盲盒售出，成交金额 "
                            + ViewMapper.formatYuan(amountCents) + " 测试币。");
        });
    }

    /**
     * 抽取失败补偿：退回买家冻结金额，奖品从 DRAWN 恢复为 AVAILABLE（清空抽取人/时间），订单 FAILED。
     * 活动状态不变（仍 ACTIVE），可继续抽取。
     */
    public void compensateBlindBoxOrder(Long orderId) {
        transactionTemplate.executeWithoutResult(status -> {
            OrderRecord order = orderRepository.findById(orderId)
                    .orElseThrow(() -> new IllegalStateException("订单不存在: " + orderId));
            if (order.getStatus() != OrderStatus.PROCESSING) {
                return;
            }
            if (order.getOrderType() != OrderType.BLIND_BOX) {
                throw new IllegalStateException("非盲盒订单: " + orderId);
            }
            long onChainTokenId = order.getTokenId();
            Long buyerId = order.getBuyerId();
            long amountCents = order.getAmountCents();
            BlindBoxItem item = blindBoxItemRepository.findByTokenId(onChainTokenId)
                    .orElseThrow(() -> new IllegalStateException("盲盒奖品记录不存在: " + onChainTokenId));
            Long itemId = item.getId();
            LocalDateTime now = LocalDateTime.now();

            int failed = orderRepository.markFailed(orderId, OrderStatus.PROCESSING, OrderStatus.FAILED, now);
            if (failed == 0) {
                return;
            }
            int restored = blindBoxItemRepository.restoreAvailable(itemId, BoxItemStatus.DRAWN, BoxItemStatus.AVAILABLE);
            if (restored == 0) {
                throw new IllegalStateException("盲盒订单 " + orderId + " 回滚失败：奖品不处于 DRAWN 状态");
            }
            userRepository.credit(buyerId, amountCents);
            notificationService.notify(buyerId, "盲盒抽取失败已退款",
                    "您的盲盒抽取未能完成，冻结金额 " + ViewMapper.formatYuan(amountCents) + " 测试币已退回余额，奖品已放回奖池。");
        });
    }

    /** 查链上 ownerOf 判断奖品归属：买家 / 平台托管 / 未知 */
    private OwnershipProbe probeOwner(long tokenId, String buyerAddress, String platformAddress) {
        try {
            String owner = chainService.ownerOf(tokenId);
            if (owner == null) {
                return OwnershipProbe.UNKNOWN;
            }
            if (owner.equalsIgnoreCase(buyerAddress)) {
                return OwnershipProbe.BUYER;
            }
            if (owner.equalsIgnoreCase(platformAddress)) {
                return OwnershipProbe.PLATFORM;
            }
            return OwnershipProbe.UNKNOWN;
        } catch (RuntimeException e) {
            return OwnershipProbe.UNKNOWN;
        }
    }
}
