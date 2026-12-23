package com.nft.platform.service;

import com.nft.platform.chain.ChainRevertException;
import com.nft.platform.chain.ChainService;
import com.nft.platform.chain.ChainTxResult;
import com.nft.platform.chain.ChainUnavailableException;
import com.nft.platform.common.BusinessException;
import com.nft.platform.common.PageResponse;
import com.nft.platform.domain.KycStatus;
import com.nft.platform.domain.OrderStatus;
import com.nft.platform.domain.OrderType;
import com.nft.platform.domain.ReviewStatus;
import com.nft.platform.domain.TokenStatus;
import com.nft.platform.domain.TransferType;
import com.nft.platform.dto.TokenDtos;
import com.nft.platform.entity.OrderRecord;
import com.nft.platform.entity.Series;
import com.nft.platform.entity.Token;
import com.nft.platform.entity.TransferRecord;
import com.nft.platform.entity.User;
import com.nft.platform.repository.OrderRepository;
import com.nft.platform.repository.SeriesRepository;
import com.nft.platform.repository.TokenRepository;
import com.nft.platform.repository.TransferRecordRepository;
import com.nft.platform.repository.UserRepository;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;

/**
 * 购买服务：一口价首购（PRIMARY）与挂牌转售（RESALE）共用同一套流程，严格按任务书顺序执行：
 *
 * <ol>
 *   <li>前置校验：登录、未禁用、实名通过、状态为 ON_SALE / LISTED、买家不是持有者、余额足够、幂等键未用过；</li>
 *   <li>数据库事务内：条件更新抢占 token（状态 + version + 持有者匹配才改成 LOCKED）→ 条件扣减买家余额（冻结）
 *       → 建 PROCESSING 订单；任一步失败整体回滚，抢不到返回 409“已被买走”；</li>
 *   <li>用卖家私钥调用合约 transfer(tokenId, 买家链上地址)，等待回执；</li>
 *   <li>链上成功：事务内给创作者 / 卖家 / 平台入账，token 改 OWNED 且 owner=买家、清挂牌价，
 *       订单 COMPLETED 并写真实 tx_hash 与区块号，写流转记录与双方通知；</li>
 *   <li>链上明确失败：退回买家冻结金额，token 恢复原状态，订单 FAILED，接口返回明确错误；</li>
 *   <li>链不可达/回执缺失：先按 tokenId 查链上 ownerOf 判断结果——已是买家则补定稿，仍是卖家则退款，
 *       查不到结果则保持 PROCESSING（冻结中）等启动恢复对账，绝不盲目重发 transfer。</li>
 * </ol>
 */
@Service
public class PurchaseService {

    private final OrderRepository orderRepository;
    private final TokenRepository tokenRepository;
    private final SeriesRepository seriesRepository;
    private final UserRepository userRepository;
    private final TransferRecordRepository transferRecordRepository;
    private final ChainService chainService;
    private final WalletService walletService;
    private final UserService userService;
    private final NotificationService notificationService;
    private final ViewMapper viewMapper;
    private final TransactionTemplate transactionTemplate;

    public PurchaseService(OrderRepository orderRepository, TokenRepository tokenRepository,
                           SeriesRepository seriesRepository, UserRepository userRepository,
                           TransferRecordRepository transferRecordRepository, ChainService chainService,
                           WalletService walletService, UserService userService,
                           NotificationService notificationService, ViewMapper viewMapper,
                           TransactionTemplate transactionTemplate) {
        this.orderRepository = orderRepository;
        this.tokenRepository = tokenRepository;
        this.seriesRepository = seriesRepository;
        this.userRepository = userRepository;
        this.transferRecordRepository = transferRecordRepository;
        this.chainService = chainService;
        this.walletService = walletService;
        this.userService = userService;
        this.notificationService = notificationService;
        this.viewMapper = viewMapper;
        this.transactionTemplate = transactionTemplate;
    }

    /** 事务 2 锁定的上下文（后续链上调用与定稿都只依赖这里的值，不再依赖已脱离持久化上下文的实体） */
    private record LockContext(Long orderId, Long tokenPk, Long seriesId, long onChainTokenId, Long sellerId, Long buyerId,
                               OrderType orderType, long amountCents, long feeCents, long royaltyCents,
                               long sellerIncomeCents, String buyerAddress, String sellerAddress) {
    }

    private enum OwnershipProbe {BUYER, SELLER, UNKNOWN}

    // ------------------------------------------------------------------
    // 购买主流程
    // ------------------------------------------------------------------

    public TokenDtos.PurchaseResult purchase(Long buyerId, TokenDtos.PurchaseRequest request) {
        // 第 1 步：前置校验（快速失败；并发安全由第 2 步条件更新保证）
        userService.requireKycApproved(buyerId);
        if (orderRepository.existsByIdempotencyKey(request.idempotencyKey())) {
            throw BusinessException.conflict("DUPLICATE_IDEMPOTENCY_KEY", "该幂等键已被使用，请勿重复提交");
        }

        // 第 2 步：事务内抢占 token、扣减余额（冻结）、创建 PROCESSING 订单
        LockContext context = transactionTemplate.execute(status -> lockAndCreateOrder(buyerId, request));
        if (context == null) {
            throw new IllegalStateException("创建订单失败");
        }

        // 第 3 步：用卖家私钥调用合约 transfer(tokenId, 买家链上地址)
        String sellerPrivateKey;
        try {
            User seller = userRepository.findById(context.sellerId())
                    .orElseThrow(() -> new IllegalStateException("卖家不存在"));
            sellerPrivateKey = walletService.decryptPrivateKey(seller);
        } catch (RuntimeException e) {
            // 本地无法取得卖家签名私钥：没有发出任何链上交易，确定失败，直接退款解锁
            compensateFail(context.orderId());
            throw BusinessException.badGateway("SELLER_SIGNING_KEY_UNAVAILABLE", "卖家签名密钥不可用，购买失败，款项已退回");
        }

        String txHash = null;
        Long blockNumber = null;
        try {
            ChainTxResult result = chainService.transfer(sellerPrivateKey, context.onChainTokenId(), context.buyerAddress());
            txHash = result.txHash();
            blockNumber = result.blockNumber();
        } catch (ChainRevertException e) {
            // 第 5 步：链上明确失败（回执状态非 0）→ 退款、解锁、订单 FAILED
            compensateFail(context.orderId());
            throw BusinessException.conflict("CHAIN_TRANSFER_REJECTED",
                    "链上转移被拒绝，购买失败，款项已退回：" + e.getMessage());
        } catch (ChainUnavailableException e) {
            // 第 6 步：结果未知（超时/节点不可达/回执缺失）→ 先查链，绝不盲目重发 transfer
            OwnershipProbe probe = probeOwner(context.onChainTokenId(), context.buyerAddress(), context.sellerAddress());
            if (probe == OwnershipProbe.BUYER) {
                // 链上其实已转给买家：补走定稿；txHash 未知就留空，绝不编造
                txHash = null;
                blockNumber = null;
            } else if (probe == OwnershipProbe.SELLER) {
                // 链上仍是卖家：确定没有转出，退款解锁
                compensateFail(context.orderId());
                throw BusinessException.serviceUnavailable("CHAIN_UNAVAILABLE", "链节点不可用，购买失败，款项已退回");
            } else {
                // 链上结果未知：保持 PROCESSING 与 LOCKED（款项冻结），等待启动恢复对账
                throw BusinessException.serviceUnavailable("CHAIN_STATUS_UNKNOWN",
                        "链上结果未知，订单保持处理中且款项冻结，系统将在恢复对账时自动处理，请勿重复提交");
            }
        }

        // 第 4 步：链上成功 → 定稿入账（真实 txHash 可能为空：仅当回执缺失但链上已确认时）
        finalizePurchase(context.orderId(), txHash, blockNumber);

        OrderRecord order = orderRepository.findById(context.orderId())
                .orElseThrow(() -> new IllegalStateException("订单不存在"));
        return new TokenDtos.PurchaseResult(order.getId(), order.getStatus(), order.getOrderType(), order.getTokenId(),
                order.getAmountCents(), order.getFeeCents(), order.getRoyaltyCents(), order.getSellerIncomeCents(),
                order.getTxHash(), order.getBlockNumber(),
                txHash == null ? "购买成功（未取得交易回执哈希，已按链上 ownerOf 核对定稿）" : "购买成功");
    }

    /**
     * 第 2 步事务：条件更新抢占 token → 条件扣款 → 建 PROCESSING 订单。任何一步失败都抛异常使整个事务回滚。
     */
    private LockContext lockAndCreateOrder(Long buyerId, TokenDtos.PurchaseRequest request) {
        User buyer = userRepository.findById(buyerId)
                .orElseThrow(() -> BusinessException.unauthorized("UNAUTHENTICATED", "用户不存在"));
        if (buyer.isDisabled()) {
            throw BusinessException.forbidden("ACCOUNT_DISABLED", "账号已被禁用");
        }
        if (buyer.getKycStatus() != KycStatus.APPROVED) {
            throw BusinessException.forbidden("KYC_REQUIRED", "需先完成实名认证");
        }

        long onChainTokenId = request.tokenId();
        Token token = tokenRepository.findByTokenId(onChainTokenId)
                .orElseThrow(() -> BusinessException.notFound("TOKEN_NOT_FOUND", "藏品不存在"));
        if (token.getStatus() != TokenStatus.ON_SALE && token.getStatus() != TokenStatus.LISTED) {
            throw BusinessException.conflict("TOKEN_NOT_ON_SALE", "藏品当前不可购买（状态：" + token.getStatus() + "）");
        }
        if (token.getOwnerId().equals(buyerId)) {
            throw BusinessException.conflict("CANNOT_BUY_OWN_TOKEN", "不能购买自己的藏品");
        }
        Series series = seriesRepository.findById(token.getSeriesId())
                .orElseThrow(() -> BusinessException.notFound("SERIES_NOT_FOUND", "藏品所属系列不存在"));
        if (series.getReviewStatus() != ReviewStatus.APPROVED) {
            throw BusinessException.conflict("SERIES_NOT_APPROVED", "系列未通过审核，不可购买");
        }

        // 首购：按系列一口价，创作者 95% / 平台 5%；转售：按挂牌价，平台 5% / 版税 / 卖家剩余
        OrderType orderType;
        long amountCents;
        SettlementCalculator.Split split;
        if (token.getStatus() == TokenStatus.ON_SALE) {
            orderType = OrderType.PRIMARY;
            amountCents = series.getPriceCents();
            split = SettlementCalculator.primary(amountCents);
        } else {
            orderType = OrderType.RESALE;
            if (token.getResalePriceCents() == null || token.getResalePriceCents() <= 0) {
                throw BusinessException.conflict("TOKEN_NOT_PRICED", "藏品未设置有效的挂牌价");
            }
            amountCents = token.getResalePriceCents();
            split = SettlementCalculator.resale(amountCents, series.getRoyaltyPercent());
        }
        if (buyer.getBalanceCents() < amountCents) {
            throw BusinessException.badRequest("INSUFFICIENT_BALANCE", "余额不足");
        }

        // 后续的 @Modifying 条件更新会清空持久化上下文，这里先把需要的值全部取出
        Long tokenPk = token.getId();
        TokenStatus expectedStatus = token.getStatus();
        int expectedVersion = token.getVersion();
        Long sellerId = token.getOwnerId();
        Long seriesId = series.getId();
        String buyerAddress = buyer.getChainAddress();
        User seller = userRepository.findById(sellerId)
                .orElseThrow(() -> new IllegalStateException("藏品持有者不存在"));
        String sellerAddress = seller.getChainAddress();
        LocalDateTime now = LocalDateTime.now();

        // 条件更新抢占 token：状态 + version + 持有者同时匹配才改成 LOCKED，抢不到即 409
        int locked = tokenRepository.lockForPurchase(tokenPk, expectedStatus, expectedVersion, sellerId,
                TokenStatus.LOCKED, now);
        if (locked == 0) {
            throw BusinessException.conflict("TOKEN_ALREADY_SOLD", "藏品已被买走，请刷新后重试");
        }
        // 条件扣减买家余额（冻结）；余额不足时抛异常，整个事务回滚，token 抢占一并撤销
        int debited = userRepository.debit(buyerId, amountCents);
        if (debited == 0) {
            throw BusinessException.badRequest("INSUFFICIENT_BALANCE", "余额不足");
        }

        OrderRecord order = new OrderRecord();
        order.setOrderType(orderType);
        order.setBuyerId(buyerId);
        order.setSellerId(sellerId);
        order.setTokenId(onChainTokenId);
        order.setAmountCents(amountCents);
        order.setFeeCents(split.feeCents());
        order.setRoyaltyCents(split.royaltyCents());
        order.setSellerIncomeCents(split.sellerIncomeCents());
        order.setStatus(OrderStatus.PROCESSING);
        order.setIdempotencyKey(request.idempotencyKey());
        try {
            order = orderRepository.saveAndFlush(order);
        } catch (DataIntegrityViolationException e) {
            // 并发使用同一幂等键：唯一索引兜底，事务回滚，不扣款
            throw BusinessException.conflict("DUPLICATE_IDEMPOTENCY_KEY", "该幂等键已被使用，请勿重复提交");
        }

        return new LockContext(order.getId(), tokenPk, seriesId, onChainTokenId, sellerId, buyerId, orderType,
                amountCents, split.feeCents(), split.royaltyCents(), split.sellerIncomeCents(),
                buyerAddress, sellerAddress);
    }

    // ------------------------------------------------------------------
    // 第 4 步：定稿入账（链上成功后调用；启动恢复也会调用）
    // ------------------------------------------------------------------

    /**
     * 定稿：PROCESSING → COMPLETED，token LOCKED → OWNED（owner=买家、清挂牌价），
     * 按分账规则入账并写流转记录与通知。整个过程在一个事务内；订单状态迁移带 PROCESSING 条件，天然幂等。
     *
     * @param txHash      真实交易哈希；仅当回执缺失但已通过链上 ownerOf 确认成功时为 null（不伪造）
     * @param blockNumber 真实区块号；同上可为 null
     */
    public void finalizePurchase(Long orderId, String txHash, Long blockNumber) {
        transactionTemplate.executeWithoutResult(status -> {
            OrderRecord order = orderRepository.findById(orderId)
                    .orElseThrow(() -> new IllegalStateException("订单不存在: " + orderId));
            if (order.getStatus() != OrderStatus.PROCESSING) {
                return; // 已被定稿或已失败，幂等返回
            }
            OrderType type = order.getOrderType();
            if (type == OrderType.BLIND_BOX) {
                throw new IllegalStateException("盲盒订单不能按普通购买流程定稿: " + orderId);
            }
            long onChainTokenId = order.getTokenId();
            Long buyerId = order.getBuyerId();
            Long sellerId = order.getSellerId();
            long amountCents = order.getAmountCents();
            long feeCents = order.getFeeCents();
            long royaltyCents = order.getRoyaltyCents();
            long sellerIncomeCents = order.getSellerIncomeCents();

            Token token = tokenRepository.findByTokenId(onChainTokenId)
                    .orElseThrow(() -> new IllegalStateException("token 不存在: " + onChainTokenId));
            Series series = seriesRepository.findById(token.getSeriesId())
                    .orElseThrow(() -> new IllegalStateException("系列不存在: " + token.getSeriesId()));
            Long tokenPk = token.getId();
            Long creatorId = series.getCreatorId();
            String seriesName = series.getName();
            Long platformId = userService.platformAccount().getId();

            SettlementCalculator.Split split = new SettlementCalculator.Split(amountCents, feeCents, royaltyCents, sellerIncomeCents);
            boolean sellerIsCreator = sellerId.equals(creatorId);
            SettlementCalculator.Payouts payouts = SettlementCalculator.payouts(type, split, sellerIsCreator);
            LocalDateTime now = LocalDateTime.now();

            // 先抢占订单状态迁移：只有把 PROCESSING 改成 COMPLETED 的那一次才继续入账，避免重复打款
            int orderUpdated = orderRepository.completeWithTx(orderId, OrderStatus.PROCESSING, OrderStatus.COMPLETED,
                    txHash, blockNumber, now);
            if (orderUpdated == 0) {
                return;
            }
            // token 必须仍处于购买锁定态且持有者为卖家
            int tokenUpdated = tokenRepository.transferOwnership(tokenPk, TokenStatus.LOCKED, sellerId,
                    TokenStatus.OWNED, buyerId, now);
            if (tokenUpdated == 0) {
                throw new IllegalStateException("订单 " + orderId + " 定稿失败：token 不处于 LOCKED 状态");
            }

            // 入账：首购 → 创作者所得（= 成交额 - 手续费）+ 平台手续费；
            //       转售 → 卖家所得 + 创作者版税（卖家即创作者时合并入创作者账户）+ 平台手续费
            if (payouts.creatorCents() > 0) {
                userRepository.credit(creatorId, payouts.creatorCents());
            }
            if (payouts.sellerCents() > 0) {
                userRepository.credit(sellerId, payouts.sellerCents());
            }
            if (payouts.platformCents() > 0) {
                userRepository.credit(platformId, payouts.platformCents());
            }

            // 流转记录
            TransferRecord record = new TransferRecord();
            record.setTokenId(onChainTokenId);
            record.setFromUserId(sellerId);
            record.setToUserId(buyerId);
            record.setRecordType(type == OrderType.PRIMARY ? TransferType.PRIMARY : TransferType.RESALE);
            record.setTxHash(txHash);
            record.setBlockNumber(blockNumber);
            transferRecordRepository.save(record);

            // 双方通知
            notificationService.notify(buyerId, "购买成功",
                    "您已成功购买《" + seriesName + "》第 " + onChainTokenId + " 号藏品，成交金额 "
                            + ViewMapper.formatYuan(amountCents) + " 测试币。");
            notificationService.notify(sellerId, "藏品已售出",
                    "您的藏品《" + seriesName + "》第 " + onChainTokenId + " 号已售出，成交金额 "
                            + ViewMapper.formatYuan(amountCents) + " 测试币。");
            if (type == OrderType.RESALE && !sellerIsCreator && royaltyCents > 0) {
                notificationService.notify(creatorId, "版税到账",
                        "您的作品《" + seriesName + "》第 " + onChainTokenId + " 号发生转售，您获得版税 "
                                + ViewMapper.formatYuan(royaltyCents) + " 测试币。");
            }
        });
    }

    // ------------------------------------------------------------------
    // 第 5 步：失败补偿（退款 + 解锁 + 订单 FAILED）
    // ------------------------------------------------------------------

    /**
     * 普通购买订单（PRIMARY / RESALE）失败补偿：退回买家冻结金额，token 恢复原状态（首购 ON_SALE / 转售 LISTED，
     * 挂牌价保持不变），订单置 FAILED。订单状态迁移带 PROCESSING 条件，天然幂等。
     */
    public void compensateFail(Long orderId) {
        transactionTemplate.executeWithoutResult(status -> {
            OrderRecord order = orderRepository.findById(orderId)
                    .orElseThrow(() -> new IllegalStateException("订单不存在: " + orderId));
            if (order.getStatus() != OrderStatus.PROCESSING) {
                return;
            }
            OrderType type = order.getOrderType();
            if (type == OrderType.BLIND_BOX) {
                throw new IllegalStateException("盲盒订单不能按普通购买流程回滚: " + orderId);
            }
            long onChainTokenId = order.getTokenId();
            Long buyerId = order.getBuyerId();
            Long sellerId = order.getSellerId();
            long amountCents = order.getAmountCents();
            Token token = tokenRepository.findByTokenId(onChainTokenId)
                    .orElseThrow(() -> new IllegalStateException("token 不存在: " + onChainTokenId));
            Long tokenPk = token.getId();
            TokenStatus restoredStatus = type == OrderType.PRIMARY ? TokenStatus.ON_SALE : TokenStatus.LISTED;
            LocalDateTime now = LocalDateTime.now();

            int failed = orderRepository.markFailed(orderId, OrderStatus.PROCESSING, OrderStatus.FAILED, now);
            if (failed == 0) {
                return;
            }
            int tokenRestored = tokenRepository.restoreStatus(tokenPk, TokenStatus.LOCKED, sellerId, restoredStatus, now);
            if (tokenRestored == 0) {
                throw new IllegalStateException("订单 " + orderId + " 回滚失败：token 不处于 LOCKED 状态");
            }
            userRepository.credit(buyerId, amountCents);
            notificationService.notify(buyerId, "购买失败已退款",
                    "您的购买未能完成，冻结金额 " + ViewMapper.formatYuan(amountCents) + " 测试币已退回余额。");
        });
    }

    /** 查链上 ownerOf 判断 token 当前归属：买家 / 卖家 / 未知（链不可达或归属异常） */
    private OwnershipProbe probeOwner(long tokenId, String buyerAddress, String sellerAddress) {
        try {
            String owner = chainService.ownerOf(tokenId);
            if (owner == null) {
                return OwnershipProbe.UNKNOWN;
            }
            if (owner.equalsIgnoreCase(buyerAddress)) {
                return OwnershipProbe.BUYER;
            }
            if (owner.equalsIgnoreCase(sellerAddress)) {
                return OwnershipProbe.SELLER;
            }
            return OwnershipProbe.UNKNOWN;
        } catch (RuntimeException e) {
            return OwnershipProbe.UNKNOWN;
        }
    }

    // ------------------------------------------------------------------
    // 我的订单
    // ------------------------------------------------------------------

    @Transactional(readOnly = true)
    public PageResponse<TokenDtos.OrderView> myOrders(Long userId, int page, int size) {
        userService.requireActive(userId);
        Pageable pageable = PageRequest.of(Math.max(page, 0), Math.min(Math.max(size, 1), 100));
        Page<OrderRecord> orders = orderRepository.findByBuyerIdOrSellerIdOrderByIdDesc(userId, userId, pageable);
        return PageResponse.of(orders, this::toOrderView);
    }

    /** 单条订单视图（订单号、链上 tokenId 关联出系列名与图片） */
    public TokenDtos.OrderView toOrderView(OrderRecord order) {
        User buyer = userRepository.findById(order.getBuyerId()).orElse(null);
        User seller = userRepository.findById(order.getSellerId()).orElse(null);
        Token token = tokenRepository.findByTokenId(order.getTokenId()).orElse(null);
        Series series = token == null ? null : seriesRepository.findById(token.getSeriesId()).orElse(null);
        return viewMapper.toOrderView(order, buyer, seller, token, series);
    }
}
