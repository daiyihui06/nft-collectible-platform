package com.nft.platform.service;

import com.nft.platform.AbstractIntegrationTest;
import com.nft.platform.chain.ChainRevertException;
import com.nft.platform.chain.ChainUnavailableException;
import com.nft.platform.common.BusinessException;
import com.nft.platform.domain.OrderStatus;
import com.nft.platform.domain.OrderType;
import com.nft.platform.domain.TokenStatus;
import com.nft.platform.domain.TransferType;
import com.nft.platform.dto.CreatorDtos;
import com.nft.platform.dto.TokenDtos;
import com.nft.platform.entity.OrderRecord;
import com.nft.platform.entity.Series;
import com.nft.platform.entity.Token;
import com.nft.platform.entity.TransferRecord;
import com.nft.platform.entity.User;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;

/**
 * 购买流程集成测试（真实 MySQL 8 + mock 的 ChainService）：
 * <ul>
 *   <li>验收项 2：余额不足、未实名、买自己的藏品、重复 idempotency_key 均被拒绝且不扣款；</li>
 *   <li>验收项 3：两人并发买同一份，只有一人成功，另一人 409 且不扣款；</li>
 *   <li>验收项 4：链上 transfer 失败 → 退款、解锁、订单 FAILED；链连不上 → 503（并区分链上实际结果）；</li>
 *   <li>验收项 5：PROCESSING 订单恢复——链上已转移则定稿入账，未转移则退款；</li>
 *   <li>分账落库：首购 95%/5%，转售 5% 手续费 + 版税 + 卖家剩余，金额全部为 long 分。</li>
 * </ul>
 */
class PurchaseFlowIntegrationTest extends AbstractIntegrationTest {

    private static TokenDtos.PurchaseRequest request(long tokenId, String key) {
        return new TokenDtos.PurchaseRequest(tokenId, key);
    }

    // ------------------------------------------------------------------
    // 验收项 2：各类拒绝均不扣款
    // ------------------------------------------------------------------

    @Test
    @DisplayName("拒绝场景均不扣款：余额不足、未实名、买自己的藏品、被禁用、重复幂等键、藏品不存在")
    void rejectionsDoNotCharge() {
        User creator = approvedCreator("creator");
        User buyer = kycUser("buyer1");
        User other = kycUser("buyer2");
        Series series = mintApprovedSeries(creator, 10_000L, 1, 10);
        Token token = tokensOf(series).get(0);
        long tokenId = token.getTokenId();

        // (1) 余额不足：把买家余额改为 9,999 分
        jdbcTemplate.update("UPDATE users SET balance_cents = 9999 WHERE id = ?", other.getId());
        BusinessException poor = expectBusiness(() -> purchaseService.purchase(other.getId(), request(tokenId, "key-poor")));
        assertThat(poor.getStatus()).isEqualTo(org.springframework.http.HttpStatus.BAD_REQUEST);
        assertThat(poor.getCode()).isEqualTo("INSUFFICIENT_BALANCE");
        assertThat(balanceOf(other.getId())).isEqualTo(9_999L);
        assertThat(statusOf(token)).isEqualTo(TokenStatus.ON_SALE);
        assertThat(orderRepository.count()).isZero();
        verify(chainService, never()).transfer(anyString(), anyLong(), anyString());

        // (2) 未实名：注册后直接购买
        User noKyc = register("nokyc");
        BusinessException kyc = expectBusiness(() -> purchaseService.purchase(noKyc.getId(), request(tokenId, "key-nokyc")));
        assertThat(kyc.getStatus()).isEqualTo(org.springframework.http.HttpStatus.FORBIDDEN);
        assertThat(kyc.getCode()).isEqualTo("KYC_REQUIRED");
        assertThat(balanceOf(noKyc.getId())).isEqualTo(1_000_000L);
        assertThat(orderRepository.count()).isZero();

        // (2b) 实名申请审核中（PENDING）同样不可购买
        authService.submitKyc(noKyc.getId(), "张三");
        BusinessException pendingKyc = expectBusiness(() -> purchaseService.purchase(noKyc.getId(), request(tokenId, "key-kyc-pending")));
        assertThat(pendingKyc.getCode()).isEqualTo("KYC_REQUIRED");
        assertThat(balanceOf(noKyc.getId())).isEqualTo(1_000_000L);

        // (3) 买自己的藏品：创作者本人（已实名）购买自己尚未售出的藏品
        jdbcTemplate.update("UPDATE users SET kyc_status = 'APPROVED' WHERE id = ?", creator.getId());
        long creatorBalance = balanceOf(creator.getId());
        BusinessException own = expectBusiness(() -> purchaseService.purchase(creator.getId(), request(tokenId, "key-own")));
        assertThat(own.getStatus()).isEqualTo(org.springframework.http.HttpStatus.CONFLICT);
        assertThat(own.getCode()).isEqualTo("CANNOT_BUY_OWN_TOKEN");
        assertThat(balanceOf(creator.getId())).isEqualTo(creatorBalance);
        assertThat(statusOf(token)).isEqualTo(TokenStatus.ON_SALE);
        assertThat(orderRepository.count()).isZero();

        // (4) 被禁用用户不可购买
        jdbcTemplate.update("UPDATE users SET disabled = 1 WHERE id = ?", other.getId());
        BusinessException disabled = expectBusiness(() -> purchaseService.purchase(other.getId(), request(tokenId, "key-disabled")));
        assertThat(disabled.getStatus()).isEqualTo(org.springframework.http.HttpStatus.FORBIDDEN);
        assertThat(disabled.getCode()).isEqualTo("ACCOUNT_DISABLED");
        assertThat(balanceOf(other.getId())).isEqualTo(9_999L);
        jdbcTemplate.update("UPDATE users SET disabled = 0 WHERE id = ?", other.getId());

        // (5) 第一次正常购买成功
        TokenDtos.PurchaseResult first = purchaseService.purchase(buyer.getId(), request(tokenId, "key-once"));
        assertThat(first.status()).isEqualTo(OrderStatus.COMPLETED);
        assertThat(balanceOf(buyer.getId())).isEqualTo(1_000_000L - 10_000L);
        verify(chainService, times(1)).transfer(anyString(), anyLong(), anyString());

        // (6) 重复使用同一 idempotency_key：409，不再扣款、不再调链
        long buyerBalanceAfterFirst = balanceOf(buyer.getId());
        BusinessException duplicate = expectBusiness(() -> purchaseService.purchase(buyer.getId(), request(tokenId, "key-once")));
        assertThat(duplicate.getStatus()).isEqualTo(org.springframework.http.HttpStatus.CONFLICT);
        assertThat(duplicate.getCode()).isEqualTo("DUPLICATE_IDEMPOTENCY_KEY");
        assertThat(balanceOf(buyer.getId())).isEqualTo(buyerBalanceAfterFirst);
        assertThat(orderRepository.count()).isEqualTo(1L);
        verify(chainService, times(1)).transfer(anyString(), anyLong(), anyString());

        // (6b) 另一用户复用同一幂等键购买另一份藏品：同样被拒且不扣款
        Series series2 = mintApprovedSeries(creator, 5_000L, 1, 0);
        long tokenId2 = tokensOf(series2).get(0).getTokenId();
        // 先给 other 充值到足够余额，确保拒绝原因只能是幂等键
        jdbcTemplate.update("UPDATE users SET balance_cents = 100000 WHERE id = ?", other.getId());
        BusinessException duplicateKey = expectBusiness(() -> purchaseService.purchase(other.getId(), request(tokenId2, "key-once")));
        assertThat(duplicateKey.getStatus()).isEqualTo(org.springframework.http.HttpStatus.CONFLICT);
        assertThat(duplicateKey.getCode()).isEqualTo("DUPLICATE_IDEMPOTENCY_KEY");
        assertThat(balanceOf(other.getId())).isEqualTo(100_000L);
        assertThat(reload(tokensOf(series2).get(0)).getStatus()).isEqualTo(TokenStatus.ON_SALE);
        assertThat(orderRepository.count()).isEqualTo(1L);
        verify(chainService, times(1)).transfer(anyString(), anyLong(), anyString());

        // (7) 不存在的 tokenId → 404，不扣款
        BusinessException notFound = expectBusiness(() -> purchaseService.purchase(other.getId(), request(999_999L, "key-missing")));
        assertThat(notFound.getStatus()).isEqualTo(org.springframework.http.HttpStatus.NOT_FOUND);
        assertThat(notFound.getCode()).isEqualTo("TOKEN_NOT_FOUND");
        assertThat(balanceOf(other.getId())).isEqualTo(100_000L);
    }

    // ------------------------------------------------------------------
    // 首购分账与落库
    // ------------------------------------------------------------------

    @Test
    @DisplayName("一口价首购：买家付全款，创作者得 95%（向下取整的零头归创作者），平台得 5%，订单/藏品/流转记录/通知/收益明细一致")
    void primaryPurchaseSettlesAndRecords() {
        User creator = approvedCreator("creator");
        User buyer = kycUser("buyer");
        Series series = mintApprovedSeries(creator, 12_345L, 1, 10);
        Token token = tokensOf(series).get(0);
        long tokenId = token.getTokenId();
        String creatorPrivateKey = walletService.decryptPrivateKey(creator);

        // 12,345 分：手续费 floor(617.25)=617，创作者 11,728
        TokenDtos.PurchaseResult result = purchaseService.purchase(buyer.getId(), request(tokenId, "primary-1"));

        assertThat(result.status()).isEqualTo(OrderStatus.COMPLETED);
        assertThat(result.orderType()).isEqualTo(OrderType.PRIMARY);
        assertThat(result.tokenId()).isEqualTo(tokenId);
        assertThat(result.amountCents()).isEqualTo(12_345L);
        assertThat(result.feeCents()).isEqualTo(617L);
        assertThat(result.royaltyCents()).isZero();
        assertThat(result.sellerIncomeCents()).isEqualTo(11_728L);
        assertThat(result.feeCents() + result.royaltyCents() + result.sellerIncomeCents()).isEqualTo(result.amountCents());
        assertThat(result.txHash()).startsWith("0x").hasSize(66);
        assertThat(result.blockNumber()).isEqualTo(200L);
        assertThat(result.message()).contains("购买成功");

        // 使用卖家（创作者本人）的私钥签名，转给买家的链上地址
        verify(chainService, times(1)).transfer(eq(creatorPrivateKey), eq(tokenId), eq(buyer.getChainAddress()));

        // 余额：买家 -12,345；创作者 +11,728；平台 +617
        assertThat(balanceOf(buyer.getId())).isEqualTo(1_000_000L - 12_345L);
        assertThat(balanceOf(creator.getId())).isEqualTo(1_000_000L + 11_728L);
        assertThat(balanceOf(platform().getId())).isEqualTo(617L);

        // 订单
        List<OrderRecord> orders = orderRepository.findAll();
        assertThat(orders).singleElement().satisfies(o -> {
            assertThat(o.getOrderType()).isEqualTo(OrderType.PRIMARY);
            assertThat(o.getStatus()).isEqualTo(OrderStatus.COMPLETED);
            assertThat(o.getBuyerId()).isEqualTo(buyer.getId());
            assertThat(o.getSellerId()).isEqualTo(creator.getId());
            assertThat(o.getTokenId()).isEqualTo(tokenId);
            assertThat(o.getAmountCents()).isEqualTo(12_345L);
            assertThat(o.getFeeCents()).isEqualTo(617L);
            assertThat(o.getRoyaltyCents()).isZero();
            assertThat(o.getSellerIncomeCents()).isEqualTo(11_728L);
            assertThat(o.getIdempotencyKey()).isEqualTo("primary-1");
            assertThat(o.getTxHash()).isEqualTo(result.txHash());
            assertThat(o.getBlockNumber()).isEqualTo(200L);
        });

        // 藏品：OWNED，owner=买家，无挂牌价
        Token sold = reload(token);
        assertThat(sold.getStatus()).isEqualTo(TokenStatus.OWNED);
        assertThat(sold.getOwnerId()).isEqualTo(buyer.getId());
        assertThat(sold.getResalePriceCents()).isNull();
        assertThat(sold.getVersion()).isEqualTo(token.getVersion() + 2); // 锁定 +1，定稿 +1

        // 流转记录：MINT + PRIMARY
        List<TransferRecord> records = transferRecordRepository.findByTokenIdOrderByIdDesc(tokenId);
        assertThat(records).hasSize(2);
        TransferRecord primaryRecord = records.get(0);
        assertThat(primaryRecord.getRecordType()).isEqualTo(TransferType.PRIMARY);
        assertThat(primaryRecord.getFromUserId()).isEqualTo(creator.getId());
        assertThat(primaryRecord.getToUserId()).isEqualTo(buyer.getId());
        assertThat(primaryRecord.getTxHash()).isEqualTo(result.txHash());
        assertThat(primaryRecord.getBlockNumber()).isEqualTo(200L);

        // 通知：买家“购买成功”、卖家（创作者）“藏品已售出”
        assertThat(notificationRepository.findAll()).anySatisfy(n -> {
            assertThat(n.getUserId()).isEqualTo(buyer.getId());
            assertThat(n.getTitle()).isEqualTo("购买成功");
        });
        assertThat(notificationRepository.findAll()).anySatisfy(n -> {
            assertThat(n.getUserId()).isEqualTo(creator.getId());
            assertThat(n.getTitle()).isEqualTo("藏品已售出");
        });

        // 我的订单（买家与卖家各看到 1 条）
        assertThat(purchaseService.myOrders(buyer.getId(), 0, 20).content()).singleElement()
                .satisfies(o -> assertThat(o.txHash()).isEqualTo(result.txHash()));
        assertThat(purchaseService.myOrders(creator.getId(), 0, 20).content()).hasSize(1);

        // 创作者收益明细
        CreatorDtos.CreatorSalesResponse sales = creatorService.mySales(creator.getId());
        assertThat(sales.totalIncomeCents()).isEqualTo(11_728L);
        assertThat(sales.sales()).singleElement().satisfies(s -> {
            assertThat(s.orderType()).isEqualTo(OrderType.PRIMARY);
            assertThat(s.creatorIncomeCents()).isEqualTo(11_728L);
            assertThat(s.sellerIncomeCents()).isEqualTo(11_728L);
            assertThat(s.buyerUsername()).isEqualTo("buyer");
        });
    }

    // ------------------------------------------------------------------
    // 转售分账（含取整零头）
    // ------------------------------------------------------------------

    @Test
    @DisplayName("转售：平台 5% + 创作者版税（向下取整）+ 卖家剩余；卖家所得、版税、手续费分别入账，挂牌价被清空")
    void resalePurchaseSettlesWithRoyalty() {
        User creator = approvedCreator("creator");
        User alice = kycUser("alice");
        User bob = kycUser("bob");
        Series series = mintApprovedSeries(creator, 999L, 2, 7); // 首购 999 分，版税 7%
        Token token = tokensOf(series).get(0);
        long tokenId = token.getTokenId();

        // 首购：999 → 手续费 49，创作者 950
        TokenDtos.PurchaseResult primary = purchaseService.purchase(alice.getId(), request(tokenId, "resale-primary"));
        assertThat(primary.orderType()).isEqualTo(OrderType.PRIMARY);
        assertThat(primary.feeCents()).isEqualTo(49L);
        assertThat(primary.sellerIncomeCents()).isEqualTo(950L);
        assertThat(balanceOf(alice.getId())).isEqualTo(1_000_000L - 999L);
        assertThat(balanceOf(creator.getId())).isEqualTo(1_000_000L + 950L);
        assertThat(balanceOf(platform().getId())).isEqualTo(49L);

        // Alice 挂牌 3,333 分
        TokenDtos.MyTokenView listed = tokenService.listForSale(alice.getId(), token.getId(), 3_333L);
        assertThat(listed.status()).isEqualTo(TokenStatus.LISTED);
        assertThat(listed.resalePriceCents()).isEqualTo(3_333L);

        // Bob 购买：3,333 → 手续费 floor(166.65)=166，版税 floor(233.31)=233，卖家 2,934
        TokenDtos.PurchaseResult resale = purchaseService.purchase(bob.getId(), request(tokenId, "resale-bob"));
        assertThat(resale.orderType()).isEqualTo(OrderType.RESALE);
        assertThat(resale.status()).isEqualTo(OrderStatus.COMPLETED);
        assertThat(resale.amountCents()).isEqualTo(3_333L);
        assertThat(resale.feeCents()).isEqualTo(166L);
        assertThat(resale.royaltyCents()).isEqualTo(233L);
        assertThat(resale.sellerIncomeCents()).isEqualTo(2_934L);
        assertThat(resale.feeCents() + resale.royaltyCents() + resale.sellerIncomeCents()).isEqualTo(3_333L);

        // 余额：Bob -3,333；Alice +2,934；创作者 +233 版税；平台 +166
        assertThat(balanceOf(bob.getId())).isEqualTo(1_000_000L - 3_333L);
        assertThat(balanceOf(alice.getId())).isEqualTo(1_000_000L - 999L + 2_934L);
        assertThat(balanceOf(creator.getId())).isEqualTo(1_000_000L + 950L + 233L);
        assertThat(balanceOf(platform().getId())).isEqualTo(49L + 166L);

        // 藏品：OWNED，owner=Bob，挂牌价清空
        Token sold = reload(token);
        assertThat(sold.getStatus()).isEqualTo(TokenStatus.OWNED);
        assertThat(sold.getOwnerId()).isEqualTo(bob.getId());
        assertThat(sold.getResalePriceCents()).isNull();

        // 订单与流转记录
        OrderRecord resaleOrder = orderRepository.findById(resale.orderId()).orElseThrow();
        assertThat(resaleOrder.getOrderType()).isEqualTo(OrderType.RESALE);
        assertThat(resaleOrder.getSellerId()).isEqualTo(alice.getId());
        assertThat(resaleOrder.getBuyerId()).isEqualTo(bob.getId());
        assertThat(resaleOrder.getStatus()).isEqualTo(OrderStatus.COMPLETED);
        List<TransferRecord> records = transferRecordRepository.findByTokenIdOrderByIdDesc(tokenId);
        assertThat(records).extracting(TransferRecord::getRecordType)
                .containsExactly(TransferType.RESALE, TransferType.PRIMARY, TransferType.MINT);
        assertThat(records.get(0).getFromUserId()).isEqualTo(alice.getId());
        assertThat(records.get(0).getToUserId()).isEqualTo(bob.getId());

        // 通知：买家、卖家、创作者（版税到账）
        assertThat(notificationRepository.findAll()).anySatisfy(n -> {
            assertThat(n.getUserId()).isEqualTo(bob.getId());
            assertThat(n.getTitle()).isEqualTo("购买成功");
        });
        assertThat(notificationRepository.findAll()).anySatisfy(n -> {
            assertThat(n.getUserId()).isEqualTo(alice.getId());
            assertThat(n.getTitle()).isEqualTo("藏品已售出");
        });
        assertThat(notificationRepository.findAll()).anySatisfy(n -> {
            assertThat(n.getUserId()).isEqualTo(creator.getId());
            assertThat(n.getTitle()).isEqualTo("版税到账");
            assertThat(n.getContent()).contains("2.33");
        });

        // 创作者收益：首购 950 + 转售版税 233 = 1,183
        CreatorDtos.CreatorSalesResponse sales = creatorService.mySales(creator.getId());
        assertThat(sales.totalIncomeCents()).isEqualTo(950L + 233L);
        assertThat(sales.sales()).hasSize(2);
        assertThat(sales.sales().get(0).orderType()).isEqualTo(OrderType.RESALE);
        assertThat(sales.sales().get(0).creatorIncomeCents()).isEqualTo(233L);
        assertThat(sales.sales().get(1).orderType()).isEqualTo(OrderType.PRIMARY);
        assertThat(sales.sales().get(1).creatorIncomeCents()).isEqualTo(950L);

        // 下架后恢复 OWNED（用另一份未被售出的藏品验证）
        Token second = tokensOf(series).get(1);
        TokenDtos.PurchaseResult primary2 = purchaseService.purchase(alice.getId(), request(second.getTokenId(), "resale-primary-2"));
        assertThat(primary2.status()).isEqualTo(OrderStatus.COMPLETED);
        tokenService.listForSale(alice.getId(), second.getId(), 5_000L);
        TokenDtos.MyTokenView unlisted = tokenService.unlist(alice.getId(), second.getId());
        assertThat(unlisted.status()).isEqualTo(TokenStatus.OWNED);
        assertThat(unlisted.resalePriceCents()).isNull();
        // 非挂牌状态下架 → 409
        BusinessException notListed = expectBusiness(() -> tokenService.unlist(alice.getId(), second.getId()));
        assertThat(notListed.getStatus()).isEqualTo(org.springframework.http.HttpStatus.CONFLICT);
        assertThat(notListed.getCode()).isEqualTo("TOKEN_NOT_LISTED");
        // 已转售给他人的藏品：原持有者（Alice）不再是持有者，不能再挂牌或下架
        BusinessException listSold = expectBusiness(() -> tokenService.listForSale(alice.getId(), token.getId(), 5_000L));
        assertThat(listSold.getStatus()).isEqualTo(org.springframework.http.HttpStatus.FORBIDDEN);
        assertThat(listSold.getCode()).isEqualTo("NOT_TOKEN_OWNER");
        // 非持有者不能挂牌 / 下架
        BusinessException notOwner = expectBusiness(() -> tokenService.listForSale(creator.getId(), second.getId(), 5_000L));
        assertThat(notOwner.getStatus()).isEqualTo(org.springframework.http.HttpStatus.FORBIDDEN);
        assertThat(notOwner.getCode()).isEqualTo("NOT_TOKEN_OWNER");
    }

    // ------------------------------------------------------------------
    // 验收项 3：并发购买
    // ------------------------------------------------------------------

    @Test
    @DisplayName("两人并发买同一份：只有一人成功，另一人 409 且不扣款，链上 transfer 只调用一次")
    void concurrentPurchaseOnlyOneSucceeds() throws Exception {
        User creator = approvedCreator("creator");
        User buyerA = kycUser("buyerA");
        User buyerB = kycUser("buyerB");
        Series series = mintApprovedSeries(creator, 10_000L, 1, 10);
        long tokenId = tokensOf(series).get(0).getTokenId();

        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Object>> futures = new ArrayList<>();
        try {
            for (User buyer : List.of(buyerA, buyerB)) {
                String key = "concurrent-" + buyer.getUsername();
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    start.await();
                    try {
                        return purchaseService.purchase(buyer.getId(), request(tokenId, key));
                    } catch (BusinessException e) {
                        return e;
                    }
                }));
            }
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();

            List<Object> outcomes = new ArrayList<>();
            for (Future<Object> future : futures) {
                outcomes.add(future.get(30, TimeUnit.SECONDS));
            }

            List<TokenDtos.PurchaseResult> successes = outcomes.stream()
                    .filter(o -> o instanceof TokenDtos.PurchaseResult).map(o -> (TokenDtos.PurchaseResult) o).toList();
            List<BusinessException> failures = outcomes.stream()
                    .filter(o -> o instanceof BusinessException).map(o -> (BusinessException) o).toList();

            assertThat(successes).hasSize(1);
            assertThat(failures).hasSize(1);
            BusinessException loser = failures.get(0);
            assertThat(loser.getStatus()).isEqualTo(org.springframework.http.HttpStatus.CONFLICT);
            assertThat(loser.getCode()).isIn("TOKEN_ALREADY_SOLD", "TOKEN_NOT_ON_SALE");
            assertThat(loser.getMessage()).contains("已被买走");

            // 链上只转了一次
            verify(chainService, times(1)).transfer(anyString(), anyLong(), anyString());

            // 只有一份订单且已完成
            List<OrderRecord> orders = orderRepository.findAll();
            assertThat(orders).singleElement().satisfies(o -> {
                assertThat(o.getStatus()).isEqualTo(OrderStatus.COMPLETED);
                assertThat(o.getTxHash()).startsWith("0x");
            });
            // 赢家被扣款、拿回藏品；输家余额不变（未冻结、未扣款）
            Long winnerId = orders.get(0).getBuyerId();
            Long loserId = winnerId.equals(buyerA.getId()) ? buyerB.getId() : buyerA.getId();
            assertThat(balanceOf(winnerId)).isEqualTo(1_000_000L - 10_000L);
            assertThat(balanceOf(loserId)).isEqualTo(1_000_000L);
            Token token = reload(tokensOf(series).get(0));
            assertThat(token.getStatus()).isEqualTo(TokenStatus.OWNED);
            assertThat(token.getOwnerId()).isEqualTo(winnerId);
            // 分账只发生一次
            assertThat(balanceOf(creator.getId())).isEqualTo(1_000_000L + 9_500L);
            assertThat(balanceOf(platform().getId())).isEqualTo(500L);
            assertThat(transferRecordRepository.findByTokenIdOrderByIdDesc(tokenId)).hasSize(2); // MINT + PRIMARY
            // 输家没有任何订单记录
            assertThat(orderRepository.findByBuyerIdOrSellerIdOrderByIdDesc(loserId, loserId,
                    org.springframework.data.domain.PageRequest.of(0, 10))).isEmpty();
        } finally {
            pool.shutdownNow();
        }
    }

    // ------------------------------------------------------------------
    // 验收项 4：链上 transfer 明确失败
    // ------------------------------------------------------------------

    @Test
    @DisplayName("链上 transfer 回执失败：退款、解锁恢复 ON_SALE、订单 FAILED 且无 txHash，不产生任何入账；之后可再次购买成功")
    void chainRevertRefundsAndRestoresToken() {
        User creator = approvedCreator("creator");
        User buyer = kycUser("buyer");
        Series series = mintApprovedSeries(creator, 10_000L, 1, 10);
        Token token = tokensOf(series).get(0);
        long tokenId = token.getTokenId();
        doThrow(new ChainRevertException(1, "execution reverted: caller is not token owner")).when(chainService).transfer(anyString(), anyLong(), anyString());

        BusinessException ex = expectBusiness(() -> purchaseService.purchase(buyer.getId(), request(tokenId, "revert-1")));
        assertThat(ex.getStatus()).isEqualTo(org.springframework.http.HttpStatus.CONFLICT);
        assertThat(ex.getCode()).isEqualTo("CHAIN_TRANSFER_REJECTED");
        assertThat(ex.getMessage()).contains("款项已退回");

        // 订单 FAILED、无 txHash / blockNumber
        List<OrderRecord> orders = orderRepository.findAll();
        assertThat(orders).singleElement().satisfies(o -> {
            assertThat(o.getStatus()).isEqualTo(OrderStatus.FAILED);
            assertThat(o.getTxHash()).isNull();
            assertThat(o.getBlockNumber()).isNull();
            assertThat(o.getIdempotencyKey()).isEqualTo("revert-1");
        });
        // 买家余额退回，token 恢复 ON_SALE 且仍归创作者，无任何入账
        assertThat(balanceOf(buyer.getId())).isEqualTo(1_000_000L);
        Token restored = reload(token);
        assertThat(restored.getStatus()).isEqualTo(TokenStatus.ON_SALE);
        assertThat(restored.getOwnerId()).isEqualTo(creator.getId());
        assertThat(balanceOf(creator.getId())).isEqualTo(1_000_000L);
        assertThat(balanceOf(platform().getId())).isZero();
        // 没有 PRIMARY 流转记录（只有铸造的 MINT）
        assertThat(transferRecordRepository.findByTokenIdOrderByIdDesc(tokenId))
                .extracting(TransferRecord::getRecordType).containsExactly(TransferType.MINT);
        assertThat(notificationRepository.findAll()).anySatisfy(n -> {
            assertThat(n.getUserId()).isEqualTo(buyer.getId());
            assertThat(n.getTitle()).isEqualTo("购买失败已退款");
        });

        // 链恢复后，同一买家换一个幂等键可正常购买，且只扣一次款
        doAnswer(inv -> new com.nft.platform.chain.ChainTxResult(nextTxHash(), 200L)).when(chainService).transfer(anyString(), anyLong(), anyString());
        TokenDtos.PurchaseResult retry = purchaseService.purchase(buyer.getId(), request(tokenId, "revert-retry"));
        assertThat(retry.status()).isEqualTo(OrderStatus.COMPLETED);
        assertThat(balanceOf(buyer.getId())).isEqualTo(1_000_000L - 10_000L);
        assertThat(balanceOf(creator.getId())).isEqualTo(1_000_000L + 9_500L);
        assertThat(balanceOf(platform().getId())).isEqualTo(500L);
        assertThat(orderRepository.findAll()).extracting(OrderRecord::getStatus)
                .containsExactlyInAnyOrder(OrderStatus.FAILED, OrderStatus.COMPLETED);
    }

    @Test
    @DisplayName("转售时链上 transfer 失败：退款、恢复为 LISTED 且保留挂牌价，订单 FAILED，买家和卖家均无资金变化")
    void chainRevertOnResaleRestoresListedStateAndKeepsPrice() {
        User creator = approvedCreator("creator");
        User seller = kycUser("seller");
        User buyer = kycUser("buyer");
        Series series = mintApprovedSeries(creator, 10_000L, 1, 10);
        Token token = tokensOf(series).get(0);
        long tokenId = token.getTokenId();
        purchaseService.purchase(seller.getId(), request(tokenId, "resale-setup"));
        tokenService.listForSale(seller.getId(), token.getId(), 20_000L);
        long sellerBalance = balanceOf(seller.getId());
        long creatorBalance = balanceOf(creator.getId());
        long platformBalance = balanceOf(platform().getId());

        doThrow(new ChainRevertException(2, "execution reverted")).when(chainService).transfer(anyString(), anyLong(), anyString());
        BusinessException ex = expectBusiness(() -> purchaseService.purchase(buyer.getId(), request(tokenId, "resale-revert")));
        assertThat(ex.getStatus()).isEqualTo(org.springframework.http.HttpStatus.CONFLICT);
        assertThat(ex.getCode()).isEqualTo("CHAIN_TRANSFER_REJECTED");

        assertThat(balanceOf(buyer.getId())).isEqualTo(1_000_000L);
        assertThat(balanceOf(seller.getId())).isEqualTo(sellerBalance);
        assertThat(balanceOf(creator.getId())).isEqualTo(creatorBalance);
        assertThat(balanceOf(platform().getId())).isEqualTo(platformBalance);

        Token restored = reload(token);
        assertThat(restored.getStatus()).isEqualTo(TokenStatus.LISTED);
        assertThat(restored.getOwnerId()).isEqualTo(seller.getId());
        assertThat(restored.getResalePriceCents()).isEqualTo(20_000L);
        OrderRecord failedOrder = orderRepository.findByStatusOrderByIdAsc(OrderStatus.FAILED).get(0);
        assertThat(failedOrder.getOrderType()).isEqualTo(OrderType.RESALE);
        assertThat(failedOrder.getTxHash()).isNull();

        // 下架后恢复 OWNED 且清空挂牌价
        TokenDtos.MyTokenView unlisted = tokenService.unlist(seller.getId(), token.getId());
        assertThat(unlisted.status()).isEqualTo(TokenStatus.OWNED);
        assertThat(unlisted.resalePriceCents()).isNull();
    }

    // ------------------------------------------------------------------
    // 验收项 4：链连不上（503）与三种链上实际结果
    // ------------------------------------------------------------------

    @Test
    @DisplayName("链不可达且查链确认仍是卖家：返回 503 CHAIN_UNAVAILABLE，退款解锁、订单 FAILED")
    void chainUnavailableWhenOwnerStillSellerRefunds() {
        User creator = approvedCreator("creator");
        User buyer = kycUser("buyer");
        Series series = mintApprovedSeries(creator, 10_000L, 1, 10);
        Token token = tokensOf(series).get(0);
        long tokenId = token.getTokenId();
        doThrow(new ChainUnavailableException("receipt timeout")).when(chainService).transfer(anyString(), anyLong(), anyString());
        doReturn(creator.getChainAddress()).when(chainService).ownerOf(tokenId);

        BusinessException ex = expectBusiness(() -> purchaseService.purchase(buyer.getId(), request(tokenId, "unavail-seller")));
        assertThat(ex.getStatus()).isEqualTo(org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(ex.getCode()).isEqualTo("CHAIN_UNAVAILABLE");
        assertThat(ex.getMessage()).contains("款项已退回");

        assertThat(balanceOf(buyer.getId())).isEqualTo(1_000_000L);
        assertThat(balanceOf(creator.getId())).isEqualTo(1_000_000L);
        assertThat(balanceOf(platform().getId())).isZero();
        assertThat(reload(token).getStatus()).isEqualTo(TokenStatus.ON_SALE);
        assertThat(orderRepository.findAll()).singleElement().satisfies(o -> {
            assertThat(o.getStatus()).isEqualTo(OrderStatus.FAILED);
            assertThat(o.getTxHash()).isNull();
        });
        // 只发过一次 transfer，没有盲目重发
        verify(chainService, times(1)).transfer(anyString(), anyLong(), anyString());
    }

    @Test
    @DisplayName("链不可达但查链发现其实已转给买家：补走定稿入账，订单 COMPLETED，txHash/blockNumber 留空（绝不伪造）")
    void chainUnavailableWhenAlreadyTransferredFinalizesWithNullTxHash() {
        User creator = approvedCreator("creator");
        User buyer = kycUser("buyer");
        Series series = mintApprovedSeries(creator, 10_000L, 1, 10);
        Token token = tokensOf(series).get(0);
        long tokenId = token.getTokenId();
        doThrow(new ChainUnavailableException("connection reset")).when(chainService).transfer(anyString(), anyLong(), anyString());
        doReturn(buyer.getChainAddress()).when(chainService).ownerOf(tokenId);

        TokenDtos.PurchaseResult result = purchaseService.purchase(buyer.getId(), request(tokenId, "unavail-buyer"));
        assertThat(result.status()).isEqualTo(OrderStatus.COMPLETED);
        assertThat(result.txHash()).isNull();
        assertThat(result.blockNumber()).isNull();
        assertThat(result.message()).contains("ownerOf");

        assertThat(balanceOf(buyer.getId())).isEqualTo(1_000_000L - 10_000L);
        assertThat(balanceOf(creator.getId())).isEqualTo(1_000_000L + 9_500L);
        assertThat(balanceOf(platform().getId())).isEqualTo(500L);
        Token sold = reload(token);
        assertThat(sold.getStatus()).isEqualTo(TokenStatus.OWNED);
        assertThat(sold.getOwnerId()).isEqualTo(buyer.getId());
        OrderRecord order = orderRepository.findById(result.orderId()).orElseThrow();
        assertThat(order.getStatus()).isEqualTo(OrderStatus.COMPLETED);
        assertThat(order.getTxHash()).isNull();
        assertThat(order.getBlockNumber()).isNull();
        TransferRecord primaryRecord = transferRecordRepository.findByTokenIdOrderByIdDesc(tokenId).get(0);
        assertThat(primaryRecord.getRecordType()).isEqualTo(TransferType.PRIMARY);
        assertThat(primaryRecord.getTxHash()).isNull();
        verify(chainService, times(1)).transfer(anyString(), anyLong(), anyString());
    }

    @Test
    @DisplayName("链不可达且查链也失败：返回 503 CHAIN_STATUS_UNKNOWN，订单保持 PROCESSING、token LOCKED、款项冻结，等待恢复对账")
    void chainUnavailableWhenOwnerUnknownKeepsProcessing() {
        User creator = approvedCreator("creator");
        User buyer = kycUser("buyer");
        Series series = mintApprovedSeries(creator, 10_000L, 1, 10);
        Token token = tokensOf(series).get(0);
        long tokenId = token.getTokenId();
        doThrow(new ChainUnavailableException("timeout")).when(chainService).transfer(anyString(), anyLong(), anyString());
        doThrow(new ChainUnavailableException("still unreachable")).when(chainService).ownerOf(tokenId);

        BusinessException ex = expectBusiness(() -> purchaseService.purchase(buyer.getId(), request(tokenId, "unavail-unknown")));
        assertThat(ex.getStatus()).isEqualTo(org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(ex.getCode()).isEqualTo("CHAIN_STATUS_UNKNOWN");
        assertThat(ex.getMessage()).contains("处理中");

        OrderRecord order = orderRepository.findAll().get(0);
        assertThat(order.getStatus()).isEqualTo(OrderStatus.PROCESSING);
        assertThat(order.getTxHash()).isNull();
        Token locked = reload(token);
        assertThat(locked.getStatus()).isEqualTo(TokenStatus.LOCKED);
        assertThat(locked.getOwnerId()).isEqualTo(creator.getId());
        // 款项已扣（冻结），尚未入账给任何人
        assertThat(balanceOf(buyer.getId())).isEqualTo(1_000_000L - 10_000L);
        assertThat(balanceOf(creator.getId())).isEqualTo(1_000_000L);
        assertThat(balanceOf(platform().getId())).isZero();
        assertThat(transferRecordRepository.findByTokenIdOrderByIdDesc(tokenId))
                .extracting(TransferRecord::getRecordType).containsExactly(TransferType.MINT);

        // 冻结期间其他人不能购买（token 处于 LOCKED）
        User third = kycUser("third");
        BusinessException blocked = expectBusiness(() -> purchaseService.purchase(third.getId(), request(tokenId, "third-try")));
        assertThat(blocked.getStatus()).isEqualTo(org.springframework.http.HttpStatus.CONFLICT);
        assertThat(blocked.getCode()).isEqualTo("TOKEN_NOT_ON_SALE");
    }

    // ------------------------------------------------------------------
    // 验收项 5：PROCESSING 订单恢复
    // ------------------------------------------------------------------

    /** 通过“链不可达且查链失败”路径制造一笔真实落库的 PROCESSING 订单（token LOCKED、买家已扣款冻结） */
    private OrderRecord createProcessingOrder(User buyer, Token token) {
        doThrow(new ChainUnavailableException("timeout")).when(chainService).transfer(anyString(), anyLong(), anyString());
        doThrow(new ChainUnavailableException("still unreachable")).when(chainService).ownerOf(token.getTokenId());
        BusinessException ex = expectBusiness(() -> purchaseService.purchase(buyer.getId(),
                request(token.getTokenId(), "processing-" + buyer.getUsername())));
        assertThat(ex.getStatus()).isEqualTo(org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(ex.getCode()).isEqualTo("CHAIN_STATUS_UNKNOWN");
        OrderRecord order = orderRepository.findAll().get(0);
        assertThat(order.getStatus()).isEqualTo(OrderStatus.PROCESSING);
        assertThat(reload(token).getStatus()).isEqualTo(TokenStatus.LOCKED);
        return order;
    }

    @Test
    @DisplayName("恢复：链上持有者已是买家 → 补走定稿入账（存入/流转记录 txHash 为空但不伪造），重复恢复幂等不重复入账，绝不重发 transfer")
    void recoveryFinalizesProcessingOrderWhenChainAlreadyTransferred() {
        User creator = approvedCreator("creator");
        User buyer = kycUser("buyer");
        Series series = mintApprovedSeries(creator, 10_000L, 1, 10);
        Token token = tokensOf(series).get(0);
        long tokenId = token.getTokenId();
        OrderRecord processing = createProcessingOrder(buyer, token);

        // 链已恢复，且显示 token 已归买家
        doReturn(buyer.getChainAddress()).when(chainService).ownerOf(tokenId);

        int resolved = recoveryService.recoverProcessingOrders();
        assertThat(resolved).isEqualTo(1);

        OrderRecord order = orderRepository.findById(processing.getId()).orElseThrow();
        assertThat(order.getStatus()).isEqualTo(OrderStatus.COMPLETED);
        assertThat(order.getTxHash()).isNull();
        assertThat(order.getBlockNumber()).isNull();

        Token sold = reload(token);
        assertThat(sold.getStatus()).isEqualTo(TokenStatus.OWNED);
        assertThat(sold.getOwnerId()).isEqualTo(buyer.getId());
        assertThat(balanceOf(buyer.getId())).isEqualTo(1_000_000L - 10_000L);
        assertThat(balanceOf(creator.getId())).isEqualTo(1_000_000L + 9_500L);
        assertThat(balanceOf(platform().getId())).isEqualTo(500L);

        TransferRecord primaryRecord = transferRecordRepository.findByTokenIdOrderByIdDesc(tokenId).get(0);
        assertThat(primaryRecord.getRecordType()).isEqualTo(TransferType.PRIMARY);
        assertThat(primaryRecord.getTxHash()).isNull();
        assertThat(primaryRecord.getBlockNumber()).isNull();

        // 幂等：再次执行恢复不再处理、不重复入账
        assertThat(recoveryService.recoverProcessingOrders()).isZero();
        assertThat(balanceOf(buyer.getId())).isEqualTo(1_000_000L - 10_000L);
        assertThat(balanceOf(creator.getId())).isEqualTo(1_000_000L + 9_500L);
        assertThat(balanceOf(platform().getId())).isEqualTo(500L);
        assertThat(transferRecordRepository.findByTokenIdOrderByIdDesc(tokenId)).hasSize(2);
        // 恢复全程没有重发链上 transfer
        verify(chainService, times(1)).transfer(anyString(), anyLong(), anyString());
    }

    @Test
    @DisplayName("恢复：链上持有者仍是卖家 → 退款、解锁恢复 ON_SALE、订单 FAILED；卖家与平台无入账")
    void recoveryRefundsProcessingOrderWhenChainStillSeller() {
        User creator = approvedCreator("creator");
        User buyer = kycUser("buyer");
        Series series = mintApprovedSeries(creator, 10_000L, 1, 10);
        Token token = tokensOf(series).get(0);
        long tokenId = token.getTokenId();
        OrderRecord processing = createProcessingOrder(buyer, token);

        doReturn(creator.getChainAddress()).when(chainService).ownerOf(tokenId);
        assertThat(recoveryService.recoverProcessingOrders()).isEqualTo(1);

        OrderRecord order = orderRepository.findById(processing.getId()).orElseThrow();
        assertThat(order.getStatus()).isEqualTo(OrderStatus.FAILED);
        assertThat(order.getTxHash()).isNull();
        Token restored = reload(token);
        assertThat(restored.getStatus()).isEqualTo(TokenStatus.ON_SALE);
        assertThat(restored.getOwnerId()).isEqualTo(creator.getId());
        assertThat(balanceOf(buyer.getId())).isEqualTo(1_000_000L);
        assertThat(balanceOf(creator.getId())).isEqualTo(1_000_000L);
        assertThat(balanceOf(platform().getId())).isZero();
        assertThat(transferRecordRepository.findByTokenIdOrderByIdDesc(tokenId))
                .extracting(TransferRecord::getRecordType).containsExactly(TransferType.MINT);
        assertThat(notificationRepository.findAll()).anySatisfy(n -> {
            assertThat(n.getUserId()).isEqualTo(buyer.getId());
            assertThat(n.getTitle()).isEqualTo("购买失败已退款");
        });
        // 恢复后其他买家可以正常购买
        User other = kycUser("other");
        doAnswer(inv -> new com.nft.platform.chain.ChainTxResult(nextTxHash(), 200L)).when(chainService).transfer(anyString(), anyLong(), anyString());
        TokenDtos.PurchaseResult retry = purchaseService.purchase(other.getId(), request(tokenId, "after-recovery-buy"));
        assertThat(retry.status()).isEqualTo(OrderStatus.COMPLETED);
        assertThat(balanceOf(other.getId())).isEqualTo(1_000_000L - 10_000L);
        assertThat(recoveryService.recoverProcessingOrders()).isZero();
    }

    @Test
    @DisplayName("恢复：链不可达或链上持有者既非买家也非卖家 → 订单保持 PROCESSING（不猜测、不退款、不定稿）")
    void recoveryLeavesOrderProcessingWhenChainUnreachableOrOwnerUnknown() {
        User creator = approvedCreator("creator");
        User buyer = kycUser("buyer");
        Series series = mintApprovedSeries(creator, 10_000L, 1, 10);
        Token token = tokensOf(series).get(0);
        long tokenId = token.getTokenId();
        OrderRecord processing = createProcessingOrder(buyer, token);

        // 链仍不可达
        doThrow(new ChainUnavailableException("still down")).when(chainService).ownerOf(tokenId);
        assertThat(recoveryService.recoverProcessingOrders()).isZero();
        assertThat(orderRepository.findById(processing.getId()).orElseThrow().getStatus()).isEqualTo(OrderStatus.PROCESSING);
        assertThat(reload(token).getStatus()).isEqualTo(TokenStatus.LOCKED);
        assertThat(balanceOf(buyer.getId())).isEqualTo(990_000L); // 仍冻结

        // 链上持有者是一个陌生地址（既不买家也不卖家）
        doReturn("0x" + "cd".repeat(20)).when(chainService).ownerOf(tokenId);
        assertThat(recoveryService.recoverProcessingOrders()).isZero();
        assertThat(orderRepository.findById(processing.getId()).orElseThrow().getStatus()).isEqualTo(OrderStatus.PROCESSING);
        assertThat(reload(token).getStatus()).isEqualTo(TokenStatus.LOCKED);
        assertThat(balanceOf(buyer.getId())).isEqualTo(990_000L);
        assertThat(balanceOf(creator.getId())).isEqualTo(1_000_000L);
        verify(chainService, times(1)).transfer(anyString(), anyLong(), anyString());
    }

    @Test
    @DisplayName("恢复：转售 PROCESSING 订单在链上已转给买家时按转售分账定稿（卖家所得、版税、手续费分别入账，清空挂牌价）")
    void recoveryFinalizesResaleProcessingOrder() {
        User creator = approvedCreator("creator");
        User seller = kycUser("seller");
        User buyer = kycUser("buyer");
        Series series = mintApprovedSeries(creator, 10_000L, 1, 10);
        Token token = tokensOf(series).get(0);
        long tokenId = token.getTokenId();

        // 卖家先首购并挂牌
        purchaseService.purchase(seller.getId(), request(tokenId, "recovery-resale-setup"));
        tokenService.listForSale(seller.getId(), token.getId(), 20_000L);
        long sellerBalance = balanceOf(seller.getId());
        long creatorBalance = balanceOf(creator.getId());
        long platformBalance = balanceOf(platform().getId());

        // Bob 购买时链超时且查链失败 → PROCESSING（token LOCKED）
        doThrow(new ChainUnavailableException("timeout")).when(chainService).transfer(anyString(), anyLong(), anyString());
        doThrow(new ChainUnavailableException("down")).when(chainService).ownerOf(tokenId);
        BusinessException ex = expectBusiness(() -> purchaseService.purchase(buyer.getId(), request(tokenId, "recovery-resale-buy")));
        assertThat(ex.getCode()).isEqualTo("CHAIN_STATUS_UNKNOWN");
        assertThat(reload(token).getStatus()).isEqualTo(TokenStatus.LOCKED);
        assertThat(balanceOf(buyer.getId())).isEqualTo(1_000_000L - 20_000L);

        // 恢复：链上已转给买家 → 按 RESALE 定稿
        doReturn(buyer.getChainAddress()).when(chainService).ownerOf(tokenId);
        assertThat(recoveryService.recoverProcessingOrders()).isEqualTo(1);

        OrderRecord order = orderRepository.findByIdempotencyKey("recovery-resale-buy").orElseThrow();
        assertThat(order.getOrderType()).isEqualTo(OrderType.RESALE);
        assertThat(order.getStatus()).isEqualTo(OrderStatus.COMPLETED);
        assertThat(order.getTxHash()).isNull();
        assertThat(order.getBlockNumber()).isNull();
        assertThat(balanceOf(buyer.getId())).isEqualTo(1_000_000L - 20_000L);
        assertThat(balanceOf(seller.getId())).isEqualTo(sellerBalance + 17_000L);
        assertThat(balanceOf(creator.getId())).isEqualTo(creatorBalance + 2_000L);
        assertThat(balanceOf(platform().getId())).isEqualTo(platformBalance + 1_000L);
        Token sold = reload(token);
        assertThat(sold.getStatus()).isEqualTo(TokenStatus.OWNED);
        assertThat(sold.getOwnerId()).isEqualTo(buyer.getId());
        assertThat(sold.getResalePriceCents()).isNull();
        assertThat(transferRecordRepository.findByTokenIdOrderByIdDesc(tokenId).get(0).getRecordType())
                .isEqualTo(TransferType.RESALE);
    }
}
