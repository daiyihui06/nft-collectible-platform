package com.nft.platform.service;

import com.nft.platform.AbstractIntegrationTest;
import com.nft.platform.chain.ChainRevertException;
import com.nft.platform.chain.ChainTxResult;
import com.nft.platform.chain.ChainUnavailableException;
import com.nft.platform.common.BusinessException;
import com.nft.platform.domain.BoxItemStatus;
import com.nft.platform.domain.BoxStatus;
import com.nft.platform.domain.OrderStatus;
import com.nft.platform.domain.OrderType;
import com.nft.platform.domain.Rarity;
import com.nft.platform.domain.TokenStatus;
import com.nft.platform.domain.TransferType;
import com.nft.platform.dto.BlindBoxDtos;
import com.nft.platform.dto.CreatorDtos;
import com.nft.platform.dto.TokenDtos;
import com.nft.platform.entity.BlindBox;
import com.nft.platform.entity.BlindBoxItem;
import com.nft.platform.entity.OrderRecord;
import com.nft.platform.entity.Series;
import com.nft.platform.entity.Token;
import com.nft.platform.entity.TransferRecord;
import com.nft.platform.entity.User;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;

/**
 * 验收项 8：盲盒两人并发抽最后一件只有一人成功；抽空后活动 ENDED；抽取失败退款且奖品恢复。
 * 同时覆盖入池托管、整批回滚、抽取分账（创作者 95%、平台 5%）、幂等键、链不可达探测与崩溃恢复。
 */
class BlindBoxIntegrationTest extends AbstractIntegrationTest {

    private record BoxFixture(Long boxId, List<Long> tokenIds, List<Token> tokens) {
    }

    /**
     * 准备一个已激活的盲盒：创作者铸造并审核通过 editions 份 → 建 DRAFT 活动 → 入池（逐件链上转给 platform）→ 激活。
     * 返回活动 id 与入池的链上 tokenId。
     */
    private BoxFixture activeBox(User creator, long boxPriceCents, int editions) {
        Series series = mintApprovedSeries(creator, 10_000L, editions, 10);
        List<Token> tokens = tokensOf(series);
        BlindBoxDtos.BoxView box = blindBoxService.createBox(new BlindBoxDtos.CreateBoxRequest("幸运盲盒", boxPriceCents));
        List<BlindBoxDtos.ItemSpec> specs = new ArrayList<>();
        for (int i = 0; i < tokens.size(); i++) {
            Rarity rarity = i == 0 ? Rarity.RARE : (i == 1 ? Rarity.HIDDEN : Rarity.COMMON);
            specs.add(new BlindBoxDtos.ItemSpec(tokens.get(i).getTokenId(), rarity));
        }
        blindBoxService.addItems(box.id(), new BlindBoxDtos.AddItemsRequest(specs));
        BlindBoxDtos.BoxDetailView active = blindBoxService.activate(box.id());
        assertThat(active.status()).isEqualTo(BoxStatus.ACTIVE);
        clearInvocations(chainService);
        return new BoxFixture(box.id(), tokens.stream().map(Token::getTokenId).toList(), tokens);
    }

    private long countRecords(long tokenId, TransferType type) {
        return transferRecordRepository.findByTokenIdOrderByIdDesc(tokenId).stream()
                .filter(r -> r.getRecordType() == type).count();
    }

    // ------------------------------------------------------------------
    // 入池与激活
    // ------------------------------------------------------------------

    @Test
    @DisplayName("建活动并批量入池：逐件用创作者私钥链上转给 platform 托管，成功才写奖池并把 token 改为 IN_BLIND_BOX；激活后公开可见")
    void addItemsMovesTokensToPlatformAndActivateMakesBoxPublic() {
        User creator = approvedCreator("creator");
        Series series = mintApprovedSeries(creator, 10_000L, 2, 10);
        List<Token> tokens = tokensOf(series);
        long t1 = tokens.get(0).getTokenId();
        long t2 = tokens.get(1).getTokenId();
        User platform = platform();
        String creatorKey = walletService.decryptPrivateKey(creator);

        // 建活动：DRAFT，不对外可见
        BlindBoxDtos.BoxView box = blindBoxService.createBox(new BlindBoxDtos.CreateBoxRequest("幸运盲盒", 5_000L));
        assertThat(box.status()).isEqualTo(BoxStatus.DRAFT);
        assertThat(box.priceCents()).isEqualTo(5_000L);
        assertThat(blindBoxService.listBoxes()).isEmpty();
        BusinessException hidden = expectBusiness(() -> blindBoxService.getBoxDetail(box.id()));
        assertThat(hidden.getStatus()).isEqualTo(HttpStatus.NOT_FOUND);
        // 空奖池不可激活
        BusinessException emptyActivate = expectBusiness(() -> blindBoxService.activate(box.id()));
        assertThat(emptyActivate.getStatus()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(emptyActivate.getCode()).isEqualTo("BOX_EMPTY");

        // 入池 2 件：RARE + COMMON
        BlindBoxDtos.BoxDetailView detail = blindBoxService.addItems(box.id(), new BlindBoxDtos.AddItemsRequest(List.of(
                new BlindBoxDtos.ItemSpec(t1, Rarity.RARE),
                new BlindBoxDtos.ItemSpec(t2, Rarity.COMMON))));
        assertThat(detail.status()).isEqualTo(BoxStatus.DRAFT);
        assertThat(detail.totalItems()).isEqualTo(2);
        assertThat(detail.remainingItems()).isEqualTo(2);
        assertThat(detail.pool()).extracting(BlindBoxDtos.RarityPool::rarity).containsExactly(Rarity.COMMON, Rarity.RARE);
        assertThat(detail.pool()).allSatisfy(p -> {
            assertThat(p.total()).isEqualTo(1);
            assertThat(p.remaining()).isEqualTo(1);
        });
        assertThat(detail.items()).hasSize(2);

        // 链上：两次 transfer 都用创作者私钥，转给 platform 的链上地址
        verify(chainService, times(2)).transfer(eq(creatorKey), anyLong(), eq(platform.getChainAddress()));
        // 数据库：token 改为 IN_BLIND_BOX 且 owner=platform，写 BLIND_BOX_IN 流转记录
        for (Token token : tokens) {
            Token moved = reload(token);
            assertThat(moved.getStatus()).isEqualTo(TokenStatus.IN_BLIND_BOX);
            assertThat(moved.getOwnerId()).isEqualTo(platform.getId());
            List<TransferRecord> records = transferRecordRepository.findByTokenIdOrderByIdDesc(token.getTokenId());
            assertThat(records).hasSize(2);
            assertThat(records.get(0).getRecordType()).isEqualTo(TransferType.BLIND_BOX_IN);
            assertThat(records.get(0).getFromUserId()).isEqualTo(creator.getId());
            assertThat(records.get(0).getToUserId()).isEqualTo(platform.getId());
            assertThat(records.get(0).getTxHash()).startsWith("0x");
        }

        // 已入池的 token 不能再入池（状态已不是 ON_SALE）→ 409，且不产生新的链上调用
        BusinessException again = expectBusiness(() -> blindBoxService.addItems(box.id(), new BlindBoxDtos.AddItemsRequest(List.of(
                new BlindBoxDtos.ItemSpec(t1, Rarity.COMMON)))));
        assertThat(again.getStatus()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(again.getCode()).isEqualTo("TOKEN_NOT_ON_SALE");
        verify(chainService, times(2)).transfer(anyString(), anyLong(), anyString());

        // 激活：DRAFT → ACTIVE，公开可见，奖池构成与剩余公开
        BlindBoxDtos.BoxDetailView active = blindBoxService.activate(box.id());
        assertThat(active.status()).isEqualTo(BoxStatus.ACTIVE);
        assertThat(blindBoxService.listBoxes()).singleElement().satisfies(b -> {
            assertThat(b.id()).isEqualTo(box.id());
            assertThat(b.status()).isEqualTo(BoxStatus.ACTIVE);
            assertThat(b.totalItems()).isEqualTo(2);
            assertThat(b.remainingItems()).isEqualTo(2);
        });
        BlindBoxDtos.BoxDetailView publicDetail = blindBoxService.getBoxDetail(box.id());
        assertThat(publicDetail.remainingItems()).isEqualTo(2);
        assertThat(publicDetail.pool()).hasSize(2);
        // 重复激活 → 409
        BusinessException reactivate = expectBusiness(() -> blindBoxService.activate(box.id()));
        assertThat(reactivate.getStatus()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(reactivate.getCode()).isEqualTo("BOX_NOT_DRAFT");
        // 非 DRAFT 活动不可再加奖品
        BusinessException addToActive = expectBusiness(() -> blindBoxService.addItems(box.id(),
                new BlindBoxDtos.AddItemsRequest(List.of(new BlindBoxDtos.ItemSpec(999_999L, Rarity.COMMON)))));
        assertThat(addToActive.getStatus()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(addToActive.getCode()).isEqualTo("BOX_NOT_DRAFT");
    }

    @Test
    @DisplayName("批量入池中途第 2 件链上失败：第 1 件已成功入池不回滚，第 2 件恢复 ON_SALE，活动保持 DRAFT 可继续入池，错误信息列出失败件与已成功件")
    void addItemsFailureRollsBackDatabaseAndReportsOnChainTransfers() {
        User creator = approvedCreator("creator");
        Series series = mintApprovedSeries(creator, 10_000L, 2, 10);
        List<Token> tokens = tokensOf(series);
        long t1 = tokens.get(0).getTokenId();
        long t2 = tokens.get(1).getTokenId();
        User platform = platform();
        BlindBoxDtos.BoxView box = blindBoxService.createBox(new BlindBoxDtos.CreateBoxRequest("会失败的盲盒", 5_000L));
        String firstTxHash = nextTxHash();
        doReturn(new ChainTxResult(firstTxHash, 200L))
                .doThrow(new ChainRevertException(1, "execution reverted: transfer failed"))
                .when(chainService).transfer(anyString(), anyLong(), anyString());

        BusinessException ex = expectBusiness(() -> blindBoxService.addItems(box.id(), new BlindBoxDtos.AddItemsRequest(List.of(
                new BlindBoxDtos.ItemSpec(t1, Rarity.RARE),
                new BlindBoxDtos.ItemSpec(t2, Rarity.COMMON)))));
        assertThat(ex.getStatus()).isEqualTo(HttpStatus.BAD_GATEWAY);
        assertThat(ex.getCode()).isEqualTo("BLIND_BOX_ADD_ITEMS_FAILED");
        assertThat(ex.getMessage()).contains("第 2/2 件").contains("tokenId=" + t2);
        // 已成功的第 1 件保留并在错误信息中列出（txHash 为真实值）
        assertThat(ex.getMessage()).contains("已保留").contains("tokenId=" + t1).contains(firstTxHash);
        verify(chainService, times(2)).transfer(anyString(), anyLong(), anyString());

        // 第 1 件：IN_BLIND_BOX + platform 归属 + 奖品行 + BLIND_BOX_IN 记录；第 2 件：恢复 ON_SALE 归创作者，无奖品行
        Token first = reload(tokens.get(0));
        assertThat(first.getStatus()).isEqualTo(TokenStatus.IN_BLIND_BOX);
        assertThat(first.getOwnerId()).isEqualTo(platform.getId());
        assertThat(blindBoxItemRepository.findByTokenId(t1)).isPresent();
        assertThat(blindBoxItemRepository.findByTokenId(t1).orElseThrow().getStatus()).isEqualTo(BoxItemStatus.AVAILABLE);
        List<TransferRecord> firstRecords = transferRecordRepository.findByTokenIdOrderByIdDesc(t1);
        assertThat(firstRecords.get(0).getRecordType()).isEqualTo(TransferType.BLIND_BOX_IN);
        assertThat(firstRecords.get(0).getTxHash()).isEqualTo(firstTxHash);

        Token second = reload(tokens.get(1));
        assertThat(second.getStatus()).isEqualTo(TokenStatus.ON_SALE);
        assertThat(second.getOwnerId()).isEqualTo(creator.getId());
        assertThat(second.getTokenId()).isEqualTo(t2);
        assertThat(blindBoxItemRepository.findByTokenId(t2)).isEmpty();
        assertThat(countRecords(t2, TransferType.BLIND_BOX_IN)).isZero();
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM token_lock_intents", Long.class)).isZero();

        // 活动保持 DRAFT、池内 1 件；已入池件未卡死，活动可继续入池
        BlindBox draft = blindBoxRepository.findById(box.id()).orElseThrow();
        assertThat(draft.getStatus()).isEqualTo(BoxStatus.DRAFT);
        assertThat(blindBoxItemRepository.countByBoxId(box.id())).isEqualTo(1);
        assertThat(blindBoxService.listBoxes()).isEmpty();

        // 预校验失败（token 不存在 / 重复）发生在任何链上动作之前：用新的在售 token 验证
        Series fresh = mintApprovedSeries(creator, 10_000L, 2, 10);
        long f1 = tokensOf(fresh).get(0).getTokenId();
        BusinessException missing = expectBusiness(() -> blindBoxService.addItems(box.id(), new BlindBoxDtos.AddItemsRequest(List.of(
                new BlindBoxDtos.ItemSpec(f1, Rarity.RARE), new BlindBoxDtos.ItemSpec(888_888L, Rarity.COMMON)))));
        assertThat(missing.getStatus()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(missing.getCode()).isEqualTo("TOKEN_NOT_FOUND");
        BusinessException duplicate = expectBusiness(() -> blindBoxService.addItems(box.id(), new BlindBoxDtos.AddItemsRequest(List.of(
                new BlindBoxDtos.ItemSpec(f1, Rarity.RARE), new BlindBoxDtos.ItemSpec(f1, Rarity.COMMON)))));
        assertThat(duplicate.getCode()).isEqualTo("VALIDATION_ERROR");
        verify(chainService, times(2)).transfer(anyString(), anyLong(), anyString());

        // 链恢复后只需补入第 2 件即可；活动仍 DRAFT 可续入
        doAnswer(inv -> new ChainTxResult(nextTxHash(), 200L)).when(chainService).transfer(anyString(), anyLong(), anyString());
        BlindBoxDtos.BoxDetailView afterRetry = blindBoxService.addItems(box.id(), new BlindBoxDtos.AddItemsRequest(List.of(
                new BlindBoxDtos.ItemSpec(t2, Rarity.COMMON))));
        assertThat(afterRetry.totalItems()).isEqualTo(2);
        assertThat(afterRetry.remainingItems()).isEqualTo(2);
        assertThat(reload(tokens.get(1)).getStatus()).isEqualTo(TokenStatus.IN_BLIND_BOX);
        assertThat(reload(tokens.get(1)).getOwnerId()).isEqualTo(platform.getId());

        // 两件都已入池后可正常激活
        BlindBoxDtos.BoxDetailView active = blindBoxService.activate(box.id());
        assertThat(active.status()).isEqualTo(BoxStatus.ACTIVE);
        assertThat(active.totalItems()).isEqualTo(2);
    }

    @Test
    @DisplayName("入池与购买同一件并发：只有一方成功，链上只转移一次，数据库归属/状态与链一致")
    void concurrentAddItemsAndPurchaseSameTokenOnlyOneSucceeds() throws Exception {
        User creator = approvedCreator("creator");
        User buyer = kycUser("buyer");
        Series series = mintApprovedSeries(creator, 10_000L, 1, 10);
        Token token = tokensOf(series).get(0);
        long tokenId = token.getTokenId();
        User platform = platform();
        BlindBoxDtos.BoxView box = blindBoxService.createBox(new BlindBoxDtos.CreateBoxRequest("并发盲盒", 5_000L));
        clearInvocations(chainService);

        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Future<Object> addFuture = pool.submit(() -> {
                ready.countDown();
                start.await();
                try {
                    return blindBoxService.addItems(box.id(), new BlindBoxDtos.AddItemsRequest(List.of(
                            new BlindBoxDtos.ItemSpec(tokenId, Rarity.RARE))));
                } catch (BusinessException e) {
                    return e;
                }
            });
            Future<Object> buyFuture = pool.submit(() -> {
                ready.countDown();
                start.await();
                try {
                    return purchaseService.purchase(buyer.getId(), new TokenDtos.PurchaseRequest(tokenId, "concurrent-buy-box"));
                } catch (BusinessException e) {
                    return e;
                }
            });
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            Object addOutcome = addFuture.get(30, TimeUnit.SECONDS);
            Object buyOutcome = buyFuture.get(30, TimeUnit.SECONDS);

            boolean addSucceeded = addOutcome instanceof BlindBoxDtos.BoxDetailView;
            boolean buySucceeded = buyOutcome instanceof TokenDtos.PurchaseResult;
            assertThat(addSucceeded).isNotEqualTo(buySucceeded);
            // 无论谁赢，同一份藏品只允许一次链上转移
            verify(chainService, times(1)).transfer(anyString(), anyLong(), anyString());

            Token after = reload(token);
            if (addSucceeded) {
                BusinessException buyFailure = (BusinessException) buyOutcome;
                assertThat(buyFailure.getStatus()).isEqualTo(HttpStatus.CONFLICT);
                assertThat(after.getStatus()).isEqualTo(TokenStatus.IN_BLIND_BOX);
                assertThat(after.getOwnerId()).isEqualTo(platform.getId());
                assertThat(blindBoxItemRepository.findByTokenId(tokenId)).isPresent();
                assertThat(balanceOf(buyer.getId())).isEqualTo(1_000_000L);
                verify(chainService, times(1)).transfer(eq(walletService.decryptPrivateKey(creator)), eq(tokenId),
                        eq(platform.getChainAddress()));
            } else {
                assertThat(buyOutcome).isInstanceOf(TokenDtos.PurchaseResult.class);
                BusinessException addFailure = (BusinessException) addOutcome;
                assertThat(addFailure.getStatus()).isEqualTo(HttpStatus.CONFLICT);
                assertThat(after.getStatus()).isEqualTo(TokenStatus.OWNED);
                assertThat(after.getOwnerId()).isEqualTo(buyer.getId());
                assertThat(blindBoxItemRepository.findByTokenId(tokenId)).isEmpty();
                assertThat(balanceOf(buyer.getId())).isEqualTo(1_000_000L - 10_000L);
                verify(chainService, times(1)).transfer(eq(walletService.decryptPrivateKey(creator)), eq(tokenId),
                        eq(buyer.getChainAddress()));
            }
            assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM token_lock_intents", Long.class)).isZero();
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName("入池链上结果未知保持 LOCKED 并报错；启动对账按 ownerOf 恢复：未转出→ON_SALE，已转平台→IN_BLIND_BOX 并补建奖品记录")
    void addItemsUnknownKeepsLockedAndRecoveryResolvesByOwner() {
        User creator = approvedCreator("creator");
        Series series = mintApprovedSeries(creator, 10_000L, 3, 10);
        List<Token> tokens = tokensOf(series);
        long t1 = tokens.get(0).getTokenId();
        long t2 = tokens.get(1).getTokenId();
        long t3 = tokens.get(2).getTokenId();
        User platform = platform();
        BlindBoxDtos.BoxView box = blindBoxService.createBox(new BlindBoxDtos.CreateBoxRequest("未知结果盲盒", 5_000L));
        String firstTxHash = nextTxHash();
        doReturn(new ChainTxResult(firstTxHash, 200L))
                .doThrow(new ChainUnavailableException("timeout"))
                .when(chainService).transfer(anyString(), anyLong(), anyString());
        doThrow(new ChainUnavailableException("probe down")).when(chainService).ownerOf(t2);
        doThrow(new ChainUnavailableException("probe down")).when(chainService).ownerOf(t3);

        BusinessException ex = expectBusiness(() -> blindBoxService.addItems(box.id(), new BlindBoxDtos.AddItemsRequest(List.of(
                new BlindBoxDtos.ItemSpec(t1, Rarity.RARE),
                new BlindBoxDtos.ItemSpec(t2, Rarity.HIDDEN),
                new BlindBoxDtos.ItemSpec(t3, Rarity.COMMON)))));
        assertThat(ex.getStatus()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(ex.getCode()).isEqualTo("BLIND_BOX_ADD_ITEMS_FAILED");
        assertThat(ex.getMessage()).contains("tokenId=" + t1).contains("tokenId=" + t2).contains("tokenId=" + t3)
                .contains("LOCKED").contains("对账");

        // 第 1 件正常入池；第 2、3 件保持 LOCKED（归属仍是创作者）并保留锁定意图
        assertThat(reload(tokens.get(0)).getStatus()).isEqualTo(TokenStatus.IN_BLIND_BOX);
        assertThat(reload(tokens.get(0)).getOwnerId()).isEqualTo(platform.getId());
        assertThat(reload(tokens.get(1)).getStatus()).isEqualTo(TokenStatus.LOCKED);
        assertThat(reload(tokens.get(2)).getStatus()).isEqualTo(TokenStatus.LOCKED);
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM token_lock_intents", Long.class)).isEqualTo(2);

        // 链仍不可用：对账保持 LOCKED 不乱改
        assertThat(recoveryService.recoverProcessingOrders()).isZero();
        assertThat(reload(tokens.get(1)).getStatus()).isEqualTo(TokenStatus.LOCKED);
        assertThat(reload(tokens.get(2)).getStatus()).isEqualTo(TokenStatus.LOCKED);

        // 链恢复：t2 已转给 platform → IN_BLIND_BOX + 奖品行；t3 仍归创作者 → 恢复 ON_SALE
        doReturn(platform.getChainAddress()).when(chainService).ownerOf(t2);
        doReturn(creator.getChainAddress()).when(chainService).ownerOf(t3);
        assertThat(recoveryService.recoverProcessingOrders()).isEqualTo(2);

        Token after2 = reload(tokens.get(1));
        assertThat(after2.getStatus()).isEqualTo(TokenStatus.IN_BLIND_BOX);
        assertThat(after2.getOwnerId()).isEqualTo(platform.getId());
        BlindBoxItem item2 = blindBoxItemRepository.findByTokenId(t2).orElseThrow();
        assertThat(item2.getBoxId()).isEqualTo(box.id());
        assertThat(item2.getRarity()).isEqualTo(Rarity.HIDDEN);
        assertThat(item2.getStatus()).isEqualTo(BoxItemStatus.AVAILABLE);
        TransferRecord record2 = transferRecordRepository.findByTokenIdOrderByIdDesc(t2).get(0);
        assertThat(record2.getRecordType()).isEqualTo(TransferType.BLIND_BOX_IN);
        assertThat(record2.getTxHash()).isNull();

        Token after3 = reload(tokens.get(2));
        assertThat(after3.getStatus()).isEqualTo(TokenStatus.ON_SALE);
        assertThat(after3.getOwnerId()).isEqualTo(creator.getId());
        assertThat(blindBoxItemRepository.findByTokenId(t3)).isEmpty();
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM token_lock_intents", Long.class)).isZero();
        // 幂等
        assertThat(recoveryService.recoverProcessingOrders()).isZero();
    }

    // ------------------------------------------------------------------
    // 抽取成功与分账
    // ------------------------------------------------------------------

    @Test
    @DisplayName("抽取成功：platform 私钥链上转给买家，订单 COMPLETED，创作者 95%、平台 5%，token 改 OWNED，返回揭晓结果，活动剩余减一")
    void drawSettlesAndReveals() {
        User creator = approvedCreator("creator");
        User buyer = kycUser("buyer");
        BoxFixture fixture = activeBox(creator, 5_000L, 2);
        User platform = platform();

        BlindBoxDtos.DrawResponse draw = blindBoxService.draw(buyer.getId(), fixture.boxId(), "draw-1");

        assertThat(draw.orderId()).isNotNull();
        assertThat(draw.boxId()).isEqualTo(fixture.boxId());
        assertThat(fixture.tokenIds()).contains(draw.tokenId());
        assertThat(draw.seriesName()).isNotBlank();
        assertThat(draw.imageCid()).startsWith("bafy");
        assertThat(draw.rarity()).isNotNull();
        assertThat(draw.amountCents()).isEqualTo(5_000L);
        assertThat(draw.feeCents()).isEqualTo(250L);
        assertThat(draw.royaltyCents()).isZero();
        assertThat(draw.sellerIncomeCents()).isEqualTo(4_750L);
        assertThat(draw.feeCents() + draw.royaltyCents() + draw.sellerIncomeCents()).isEqualTo(5_000L);
        assertThat(draw.status()).isEqualTo(OrderStatus.COMPLETED);
        assertThat(draw.txHash()).startsWith("0x").hasSize(66);
        assertThat(draw.blockNumber()).isEqualTo(200L);
        assertThat(draw.remainingItems()).isEqualTo(1);
        assertThat(draw.boxStatus()).isEqualTo(BoxStatus.ACTIVE);

        // 链上：platform 的私钥签名，转给买家地址
        verify(chainService, times(1)).transfer(eq(walletService.decryptPrivateKey(platform)), eq(draw.tokenId()), eq(buyer.getChainAddress()));

        // 余额：买家 -5000，创作者 +4750，平台 +250
        assertThat(balanceOf(buyer.getId())).isEqualTo(1_000_000L - 5_000L);
        assertThat(balanceOf(creator.getId())).isEqualTo(1_000_000L + 4_750L);
        assertThat(balanceOf(platform.getId())).isEqualTo(250L);

        // 订单：BLIND_BOX、COMPLETED、卖家记为平台托管账号
        OrderRecord order = orderRepository.findById(draw.orderId()).orElseThrow();
        assertThat(order.getOrderType()).isEqualTo(OrderType.BLIND_BOX);
        assertThat(order.getStatus()).isEqualTo(OrderStatus.COMPLETED);
        assertThat(order.getBuyerId()).isEqualTo(buyer.getId());
        assertThat(order.getSellerId()).isEqualTo(platform.getId());
        assertThat(order.getTokenId()).isEqualTo(draw.tokenId());
        assertThat(order.getIdempotencyKey()).isEqualTo("draw-1");
        assertThat(order.getTxHash()).isEqualTo(draw.txHash());

        // 藏品归买家；奖品 DRAWN；流转记录 BLIND_BOX_DRAW（platform → buyer）
        Token sold = tokenRepository.findByTokenId(draw.tokenId()).orElseThrow();
        assertThat(sold.getStatus()).isEqualTo(TokenStatus.OWNED);
        assertThat(sold.getOwnerId()).isEqualTo(buyer.getId());
        BlindBoxItem item = blindBoxItemRepository.findByTokenId(draw.tokenId()).orElseThrow();
        assertThat(item.getStatus()).isEqualTo(BoxItemStatus.DRAWN);
        assertThat(item.getDrawnBy()).isEqualTo(buyer.getId());
        assertThat(item.getDrawnAt()).isNotNull();
        assertThat(item.getRarity()).isEqualTo(draw.rarity());
        List<TransferRecord> records = transferRecordRepository.findByTokenIdOrderByIdDesc(draw.tokenId());
        assertThat(records.get(0).getRecordType()).isEqualTo(TransferType.BLIND_BOX_DRAW);
        assertThat(records.get(0).getFromUserId()).isEqualTo(platform.getId());
        assertThat(records.get(0).getToUserId()).isEqualTo(buyer.getId());

        // 通知双方
        assertThat(notificationRepository.findAll()).anySatisfy(n -> {
            assertThat(n.getUserId()).isEqualTo(buyer.getId());
            assertThat(n.getTitle()).isEqualTo("盲盒抽中藏品");
        });
        assertThat(notificationRepository.findAll()).anySatisfy(n -> {
            assertThat(n.getUserId()).isEqualTo(creator.getId());
            assertThat(n.getTitle()).isEqualTo("藏品通过盲盒售出");
        });

        // 创作者收益明细：盲盒按首购算，创作者所得 = sellerIncomeCents
        CreatorDtos.CreatorSalesResponse sales = creatorService.mySales(creator.getId());
        assertThat(sales.totalIncomeCents()).isEqualTo(4_750L);
        assertThat(sales.sales()).singleElement().satisfies(s -> {
            assertThat(s.orderType()).isEqualTo(OrderType.BLIND_BOX);
            assertThat(s.creatorIncomeCents()).isEqualTo(4_750L);
        });

        // 另一件仍在奖池
        long remainingAvailable = blindBoxItemRepository.findByBoxIdAndStatusOrderByIdAsc(fixture.boxId(), BoxItemStatus.AVAILABLE).size();
        assertThat(remainingAvailable).isEqualTo(1);
    }

    @Test
    @DisplayName("抽取校验：未实名 403、余额不足 400、重复幂等键 409、DRAFT 不可抽、不存在的活动 404，均不扣款且奖品仍在")
    void drawValidation() {
        User creator = approvedCreator("creator");
        User buyer = kycUser("buyer");
        User noKyc = register("nokyc");
        User poor = kycUser("poor");
        BoxFixture fixture = activeBox(creator, 5_000L, 2);

        // 未实名
        BusinessException kyc = expectBusiness(() -> blindBoxService.draw(noKyc.getId(), fixture.boxId(), "draw-nokyc"));
        assertThat(kyc.getStatus()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(kyc.getCode()).isEqualTo("KYC_REQUIRED");
        assertThat(balanceOf(noKyc.getId())).isEqualTo(1_000_000L);

        // 余额不足
        jdbcTemplate.update("UPDATE users SET balance_cents = 4999 WHERE id = ?", poor.getId());
        BusinessException balance = expectBusiness(() -> blindBoxService.draw(poor.getId(), fixture.boxId(), "draw-poor"));
        assertThat(balance.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(balance.getCode()).isEqualTo("INSUFFICIENT_BALANCE");
        assertThat(balanceOf(poor.getId())).isEqualTo(4_999L);

        // DRAFT 活动不可抽
        BlindBoxDtos.BoxView draft = blindBoxService.createBox(new BlindBoxDtos.CreateBoxRequest("草稿", 1_000L));
        BusinessException notActive = expectBusiness(() -> blindBoxService.draw(buyer.getId(), draft.id(), "draw-draft"));
        assertThat(notActive.getStatus()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(notActive.getCode()).isEqualTo("BOX_NOT_ACTIVE");

        // 不存在的活动
        BusinessException missing = expectBusiness(() -> blindBoxService.draw(buyer.getId(), 987_654L, "draw-missing"));
        assertThat(missing.getStatus()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(missing.getCode()).isEqualTo("BOX_NOT_FOUND");

        verify(chainService, never()).transfer(anyString(), anyLong(), anyString());
        assertThat(orderRepository.count()).isZero();
        assertThat(blindBoxItemRepository.countByBoxIdAndStatus(fixture.boxId(), BoxItemStatus.AVAILABLE)).isEqualTo(2);

        // 第一次抽取成功
        BlindBoxDtos.DrawResponse first = blindBoxService.draw(buyer.getId(), fixture.boxId(), "draw-once");
        assertThat(first.status()).isEqualTo(OrderStatus.COMPLETED);
        long balanceAfterFirst = balanceOf(buyer.getId());
        assertThat(balanceAfterFirst).isEqualTo(1_000_000L - 5_000L);
        verify(chainService, times(1)).transfer(anyString(), anyLong(), anyString());

        // 重复幂等键：409，不再扣款、不再抽走奖品
        BusinessException duplicate = expectBusiness(() -> blindBoxService.draw(kycUser("buyer2").getId(), fixture.boxId(), "draw-once"));
        assertThat(duplicate.getStatus()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(duplicate.getCode()).isEqualTo("DUPLICATE_IDEMPOTENCY_KEY");
        assertThat(balanceOf(buyer.getId())).isEqualTo(balanceAfterFirst);
        verify(chainService, times(1)).transfer(anyString(), anyLong(), anyString());
        assertThat(orderRepository.count()).isEqualTo(1L);
        assertThat(blindBoxItemRepository.countByBoxIdAndStatus(fixture.boxId(), BoxItemStatus.AVAILABLE)).isEqualTo(1);
    }

    // ------------------------------------------------------------------
    // 并发抽最后一件
    // ------------------------------------------------------------------

    @Test
    @DisplayName("两人并发抽最后一件：只有一人成功，另一人 409 且不扣款；抽空后活动自动 ENDED，之后不可再抽")
    void concurrentDrawOfLastItemOnlyOneSucceedsAndBoxEnds() throws Exception {
        User creator = approvedCreator("creator");
        User buyerA = kycUser("buyerA");
        User buyerB = kycUser("buyerB");
        BoxFixture fixture = activeBox(creator, 5_000L, 1);
        assertThat(fixture.tokenIds()).hasSize(1);
        long onlyTokenId = fixture.tokenIds().get(0);

        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Object>> futures = new ArrayList<>();
        try {
            for (User buyer : List.of(buyerA, buyerB)) {
                String key = "draw-concurrent-" + buyer.getUsername();
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    start.await();
                    try {
                        return blindBoxService.draw(buyer.getId(), fixture.boxId(), key);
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

            List<BlindBoxDtos.DrawResponse> successes = outcomes.stream()
                    .filter(o -> o instanceof BlindBoxDtos.DrawResponse).map(o -> (BlindBoxDtos.DrawResponse) o).toList();
            List<BusinessException> failures = outcomes.stream()
                    .filter(o -> o instanceof BusinessException).map(o -> (BusinessException) o).toList();

            assertThat(successes).hasSize(1);
            assertThat(failures).hasSize(1);
            BusinessException loser = failures.get(0);
            assertThat(loser.getStatus()).isEqualTo(HttpStatus.CONFLICT);
            assertThat(loser.getCode()).isIn("BOX_SOLD_OUT", "BOX_ENDED");

            BlindBoxDtos.DrawResponse winning = successes.get(0);
            assertThat(winning.tokenId()).isEqualTo(onlyTokenId);
            assertThat(winning.remainingItems()).isZero();
            assertThat(winning.boxStatus()).isEqualTo(BoxStatus.ENDED);
            assertThat(winning.status()).isEqualTo(OrderStatus.COMPLETED);

            // 链上只转了一次
            verify(chainService, times(1)).transfer(anyString(), anyLong(), anyString());

            // 活动抽空后自动 ENDED
            assertThat(blindBoxRepository.findById(fixture.boxId()).orElseThrow().getStatus()).isEqualTo(BoxStatus.ENDED);
            assertThat(blindBoxService.listBoxes()).singleElement().satisfies(b -> {
                assertThat(b.status()).isEqualTo(BoxStatus.ENDED);
                assertThat(b.remainingItems()).isZero();
                assertThat(b.totalItems()).isEqualTo(1);
            });

            // 唯一奖品 DRAWN，藏品归赢家；只有一笔已完成订单
            BlindBoxItem item = blindBoxItemRepository.findByTokenId(onlyTokenId).orElseThrow();
            assertThat(item.getStatus()).isEqualTo(BoxItemStatus.DRAWN);
            List<OrderRecord> orders = orderRepository.findAll();
            assertThat(orders).singleElement().satisfies(o -> {
                assertThat(o.getStatus()).isEqualTo(OrderStatus.COMPLETED);
                assertThat(o.getOrderType()).isEqualTo(OrderType.BLIND_BOX);
                assertThat(o.getTxHash()).isNotNull();
            });
            Long winnerId = orders.get(0).getBuyerId();
            Long loserId = winnerId.equals(buyerA.getId()) ? buyerB.getId() : buyerA.getId();
            assertThat(winnerId).isEqualTo(item.getDrawnBy());
            assertThat(winning.orderId()).isEqualTo(orders.get(0).getId());
            assertThat(winning.rarity()).isEqualTo(item.getRarity());
            assertThat(balanceOf(winnerId)).isEqualTo(1_000_000L - 5_000L);
            assertThat(balanceOf(loserId)).isEqualTo(1_000_000L);
            assertThat(balanceOf(creator.getId())).isEqualTo(1_000_000L + 4_750L);
            assertThat(balanceOf(platform().getId())).isEqualTo(250L);
            Token token = tokenRepository.findByTokenId(onlyTokenId).orElseThrow();
            assertThat(token.getStatus()).isEqualTo(TokenStatus.OWNED);
            assertThat(token.getOwnerId()).isEqualTo(winnerId);
            // 输家没有抽到任何奖品，也没有冻结款项：奖池记录里只有赢家一人
            assertThat(blindBoxItemRepository.findByBoxIdOrderByIdAsc(fixture.boxId()))
                    .singleElement().satisfies(i -> assertThat(i.getDrawnBy()).isEqualTo(winnerId));

            // 抽空后任何用户再抽都返回 409 BOX_ENDED，不扣款
            User third = kycUser("third");
            BusinessException ended = expectBusiness(() -> blindBoxService.draw(third.getId(), fixture.boxId(), "draw-after-end"));
            assertThat(ended.getStatus()).isEqualTo(HttpStatus.CONFLICT);
            assertThat(ended.getCode()).isEqualTo("BOX_ENDED");
            assertThat(balanceOf(third.getId())).isEqualTo(1_000_000L);
            verify(chainService, times(1)).transfer(anyString(), anyLong(), anyString());
        } finally {
            pool.shutdownNow();
        }
    }

    // ------------------------------------------------------------------
    // 抽取失败：退款、奖品恢复
    // ------------------------------------------------------------------

    @Test
    @DisplayName("抽取时链上明确失败：退款、奖品恢复 AVAILABLE、token 仍由平台托管 IN_BLIND_BOX、订单 FAILED、活动保持 ACTIVE；之后可重新抽取成功并抽空结束")
    void drawFailureRefundsAndRestoresPrize() {
        User creator = approvedCreator("creator");
        User buyer = kycUser("buyer");
        BoxFixture fixture = activeBox(creator, 5_000L, 1);
        long tokenId = fixture.tokenIds().get(0);
        doThrow(new ChainRevertException(1, "execution reverted: transfer failed")).when(chainService).transfer(anyString(), anyLong(), anyString());

        BusinessException ex = expectBusiness(() -> blindBoxService.draw(buyer.getId(), fixture.boxId(), "draw-revert"));
        assertThat(ex.getStatus()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(ex.getCode()).isEqualTo("CHAIN_TRANSFER_REJECTED");
        assertThat(ex.getMessage()).contains("款项已退回");

        // 订单 FAILED，无 txHash
        OrderRecord failedOrder = orderRepository.findAll().get(0);
        assertThat(failedOrder.getStatus()).isEqualTo(OrderStatus.FAILED);
        assertThat(failedOrder.getTxHash()).isNull();
        assertThat(failedOrder.getOrderType()).isEqualTo(OrderType.BLIND_BOX);
        // 退款：买家余额恢复；创作者与平台无入账
        assertThat(balanceOf(buyer.getId())).isEqualTo(1_000_000L);
        assertThat(balanceOf(creator.getId())).isEqualTo(1_000_000L);
        assertThat(balanceOf(platform().getId())).isZero();
        // 奖品恢复 AVAILABLE，清空抽取人与时间；token 仍 IN_BLIND_BOX 归平台托管；活动仍 ACTIVE 且剩余 1
        BlindBoxItem item = blindBoxItemRepository.findByTokenId(tokenId).orElseThrow();
        assertThat(item.getStatus()).isEqualTo(BoxItemStatus.AVAILABLE);
        assertThat(item.getDrawnBy()).isNull();
        assertThat(item.getDrawnAt()).isNull();
        Token token = tokenRepository.findByTokenId(tokenId).orElseThrow();
        assertThat(token.getStatus()).isEqualTo(TokenStatus.IN_BLIND_BOX);
        assertThat(token.getOwnerId()).isEqualTo(platform().getId());
        assertThat(blindBoxRepository.findById(fixture.boxId()).orElseThrow().getStatus()).isEqualTo(BoxStatus.ACTIVE);
        assertThat(blindBoxService.getBoxDetail(fixture.boxId()).remainingItems()).isEqualTo(1);
        assertThat(countRecords(tokenId, TransferType.BLIND_BOX_DRAW)).isZero();
        assertThat(notificationRepository.findAll()).anySatisfy(n -> {
            assertThat(n.getUserId()).isEqualTo(buyer.getId());
            assertThat(n.getTitle()).isEqualTo("盲盒抽取失败已退款");
        });

        // 链恢复后重新抽取成功：只扣一次款，抽空后 ENDED
        doAnswer(inv -> new ChainTxResult(nextTxHash(), 200L)).when(chainService).transfer(anyString(), anyLong(), anyString());
        BlindBoxDtos.DrawResponse retry = blindBoxService.draw(buyer.getId(), fixture.boxId(), "draw-retry");
        assertThat(retry.status()).isEqualTo(OrderStatus.COMPLETED);
        assertThat(retry.tokenId()).isEqualTo(tokenId);
        assertThat(retry.remainingItems()).isZero();
        assertThat(retry.boxStatus()).isEqualTo(BoxStatus.ENDED);
        assertThat(balanceOf(buyer.getId())).isEqualTo(1_000_000L - 5_000L);
        assertThat(balanceOf(creator.getId())).isEqualTo(1_000_000L + 4_750L);
        assertThat(balanceOf(platform().getId())).isEqualTo(250L);
        assertThat(tokenRepository.findByTokenId(tokenId).orElseThrow().getOwnerId()).isEqualTo(buyer.getId());
        assertThat(orderRepository.findAll()).extracting(OrderRecord::getStatus)
                .containsExactlyInAnyOrder(OrderStatus.FAILED, OrderStatus.COMPLETED);
    }

    // ------------------------------------------------------------------
    // 链不可达：先查链
    // ------------------------------------------------------------------

    @Test
    @DisplayName("抽取时链不可达但查链确认奖品仍由平台托管：503 CHAIN_UNAVAILABLE，退款并恢复奖品为 AVAILABLE，活动仍可继续抽")
    void drawChainUnavailableWhenStillPlatformRefunds() {
        User creator = approvedCreator("creator");
        User buyer = kycUser("buyer");
        BoxFixture fixture = activeBox(creator, 5_000L, 1);
        long tokenId = fixture.tokenIds().get(0);
        doThrow(new ChainUnavailableException("receipt timeout")).when(chainService).transfer(anyString(), anyLong(), anyString());
        doReturn(platform().getChainAddress()).when(chainService).ownerOf(tokenId);

        BusinessException ex = expectBusiness(() -> blindBoxService.draw(buyer.getId(), fixture.boxId(), "draw-unavail-platform"));
        assertThat(ex.getStatus()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(ex.getCode()).isEqualTo("CHAIN_UNAVAILABLE");
        assertThat(ex.getMessage()).contains("款项已退回").contains("奖品已放回奖池");

        assertThat(balanceOf(buyer.getId())).isEqualTo(1_000_000L);
        assertThat(balanceOf(creator.getId())).isEqualTo(1_000_000L);
        assertThat(balanceOf(platform().getId())).isZero();
        assertThat(blindBoxItemRepository.findByTokenId(tokenId).orElseThrow().getStatus()).isEqualTo(BoxItemStatus.AVAILABLE);
        assertThat(blindBoxRepository.findById(fixture.boxId()).orElseThrow().getStatus()).isEqualTo(BoxStatus.ACTIVE);
        assertThat(orderRepository.findAll()).singleElement().satisfies(o -> {
            assertThat(o.getStatus()).isEqualTo(OrderStatus.FAILED);
            assertThat(o.getTxHash()).isNull();
        });
        assertThat(notificationRepository.findAll()).anySatisfy(n -> assertThat(n.getTitle()).isEqualTo("盲盒抽取失败已退款"));
        verify(chainService, times(1)).transfer(anyString(), anyLong(), anyString());
    }

    @Test
    @DisplayName("抽取时链不可达但查链发现其实已转给买家：补走定稿（txHash 为空不伪造），订单 COMPLETED，活动抽空 ENDED")
    void drawChainUnavailableWhenAlreadyTransferredFinalizes() {
        User creator = approvedCreator("creator");
        User buyer = kycUser("buyer");
        BoxFixture fixture = activeBox(creator, 5_000L, 1);
        long tokenId = fixture.tokenIds().get(0);
        doThrow(new ChainUnavailableException("connection reset")).when(chainService).transfer(anyString(), anyLong(), anyString());
        doReturn(buyer.getChainAddress()).when(chainService).ownerOf(tokenId);

        BlindBoxDtos.DrawResponse draw = blindBoxService.draw(buyer.getId(), fixture.boxId(), "draw-unavail-buyer");
        assertThat(draw.status()).isEqualTo(OrderStatus.COMPLETED);
        assertThat(draw.txHash()).isNull();
        assertThat(draw.blockNumber()).isNull();
        assertThat(draw.remainingItems()).isZero();
        assertThat(draw.boxStatus()).isEqualTo(BoxStatus.ENDED);

        assertThat(balanceOf(buyer.getId())).isEqualTo(1_000_000L - 5_000L);
        assertThat(balanceOf(creator.getId())).isEqualTo(1_000_000L + 4_750L);
        assertThat(balanceOf(platform().getId())).isEqualTo(250L);
        Token token = tokenRepository.findByTokenId(tokenId).orElseThrow();
        assertThat(token.getStatus()).isEqualTo(TokenStatus.OWNED);
        assertThat(token.getOwnerId()).isEqualTo(buyer.getId());
        OrderRecord order = orderRepository.findAll().get(0);
        assertThat(order.getStatus()).isEqualTo(OrderStatus.COMPLETED);
        assertThat(order.getTxHash()).isNull();
        TransferRecord record = transferRecordRepository.findByTokenIdOrderByIdDesc(tokenId).get(0);
        assertThat(record.getRecordType()).isEqualTo(TransferType.BLIND_BOX_DRAW);
        assertThat(record.getTxHash()).isNull();
        verify(chainService, times(1)).transfer(anyString(), anyLong(), anyString());
    }

    @Test
    @DisplayName("抽取时链不可达且查链也失败：503 CHAIN_STATUS_UNKNOWN，订单保持 PROCESSING、奖品保持 DRAWN、款项冻结，绝不盲目重发")
    void drawChainUnavailableWhenOwnerUnknownKeepsProcessing() {
        User creator = approvedCreator("creator");
        User buyer = kycUser("buyer");
        BoxFixture fixture = activeBox(creator, 5_000L, 1);
        long tokenId = fixture.tokenIds().get(0);
        doThrow(new ChainUnavailableException("timeout")).when(chainService).transfer(anyString(), anyLong(), anyString());
        doThrow(new ChainUnavailableException("still unreachable")).when(chainService).ownerOf(tokenId);

        BusinessException ex = expectBusiness(() -> blindBoxService.draw(buyer.getId(), fixture.boxId(), "draw-unavail-unknown"));
        assertThat(ex.getStatus()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(ex.getCode()).isEqualTo("CHAIN_STATUS_UNKNOWN");

        OrderRecord order = orderRepository.findAll().get(0);
        assertThat(order.getStatus()).isEqualTo(OrderStatus.PROCESSING);
        assertThat(order.getTxHash()).isNull();
        assertThat(blindBoxItemRepository.findByTokenId(tokenId).orElseThrow().getStatus()).isEqualTo(BoxItemStatus.DRAWN);
        assertThat(tokenRepository.findByTokenId(tokenId).orElseThrow().getStatus()).isEqualTo(TokenStatus.IN_BLIND_BOX);
        assertThat(balanceOf(buyer.getId())).isEqualTo(1_000_000L - 5_000L); // 冻结中
        assertThat(balanceOf(creator.getId())).isEqualTo(1_000_000L);
        assertThat(balanceOf(platform().getId())).isZero();
        assertThat(blindBoxRepository.findById(fixture.boxId()).orElseThrow().getStatus()).isEqualTo(BoxStatus.ACTIVE);
        verify(chainService, times(1)).transfer(anyString(), anyLong(), anyString());

        // 冻结期间第二个人抽同一活动：奖品已 DRAWN 无可抽（活动随后 ENDED），不会重复中奖、不扣款
        User other = kycUser("other");
        BusinessException soldOut = expectBusiness(() -> blindBoxService.draw(other.getId(), fixture.boxId(), "draw-other"));
        assertThat(soldOut.getStatus()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(soldOut.getCode()).isEqualTo("BOX_SOLD_OUT");
        assertThat(balanceOf(other.getId())).isEqualTo(1_000_000L);
        assertThat(blindBoxRepository.findById(fixture.boxId()).orElseThrow().getStatus()).isEqualTo(BoxStatus.ENDED);
        verify(chainService, times(1)).transfer(anyString(), anyLong(), anyString());
    }

    // ------------------------------------------------------------------
    // 崩溃恢复（盲盒订单）
    // ------------------------------------------------------------------

    /** 制造一笔 PROCESSING 的盲盒订单：抽取时链不可达且查链失败 */
    private OrderRecord createProcessingBlindBoxOrder(User buyer, BoxFixture fixture, String key) {
        long tokenId = fixture.tokenIds().get(0);
        doThrow(new ChainUnavailableException("timeout")).when(chainService).transfer(anyString(), anyLong(), anyString());
        doThrow(new ChainUnavailableException("still unreachable")).when(chainService).ownerOf(tokenId);
        BusinessException ex = expectBusiness(() -> blindBoxService.draw(buyer.getId(), fixture.boxId(), key));
        assertThat(ex.getCode()).isEqualTo("CHAIN_STATUS_UNKNOWN");
        OrderRecord order = orderRepository.findAll().get(0);
        assertThat(order.getStatus()).isEqualTo(OrderStatus.PROCESSING);
        assertThat(blindBoxItemRepository.findByTokenId(tokenId).orElseThrow().getStatus()).isEqualTo(BoxItemStatus.DRAWN);
        assertThat(balanceOf(buyer.getId())).isEqualTo(1_000_000L - 5_000L);
        return order;
    }

    @Test
    @DisplayName("恢复盲盒订单：链上持有者已是买家 → 补定稿入账，活动 ENDED，重复恢复不重复入账，不重发 transfer")
    void recoveryFinalizesBlindBoxOrderWhenChainAlreadyTransferred() {
        User creator = approvedCreator("creator");
        User buyer = kycUser("buyer");
        BoxFixture fixture = activeBox(creator, 5_000L, 1);
        long tokenId = fixture.tokenIds().get(0);
        OrderRecord processing = createProcessingBlindBoxOrder(buyer, fixture, "blind-recovery-1");

        doReturn(buyer.getChainAddress()).when(chainService).ownerOf(tokenId);
        assertThat(recoveryService.recoverProcessingOrders()).isEqualTo(1);

        OrderRecord order = orderRepository.findById(processing.getId()).orElseThrow();
        assertThat(order.getStatus()).isEqualTo(OrderStatus.COMPLETED);
        assertThat(order.getTxHash()).isNull();
        assertThat(order.getBlockNumber()).isNull();
        Token token = tokenRepository.findByTokenId(tokenId).orElseThrow();
        assertThat(token.getStatus()).isEqualTo(TokenStatus.OWNED);
        assertThat(token.getOwnerId()).isEqualTo(buyer.getId());
        assertThat(blindBoxRepository.findById(fixture.boxId()).orElseThrow().getStatus()).isEqualTo(BoxStatus.ENDED);
        assertThat(balanceOf(buyer.getId())).isEqualTo(1_000_000L - 5_000L);
        assertThat(balanceOf(creator.getId())).isEqualTo(1_000_000L + 4_750L);
        assertThat(balanceOf(platform().getId())).isEqualTo(250L);
        TransferRecord record = transferRecordRepository.findByTokenIdOrderByIdDesc(tokenId).get(0);
        assertThat(record.getRecordType()).isEqualTo(TransferType.BLIND_BOX_DRAW);
        assertThat(record.getTxHash()).isNull();

        // 幂等：再次恢复不做任何事
        assertThat(recoveryService.recoverProcessingOrders()).isZero();
        assertThat(balanceOf(buyer.getId())).isEqualTo(1_000_000L - 5_000L);
        assertThat(balanceOf(creator.getId())).isEqualTo(1_000_000L + 4_750L);
        assertThat(balanceOf(platform().getId())).isEqualTo(250L);
        // 恢复不重发 transfer
        verify(chainService, times(1)).transfer(anyString(), anyLong(), anyString());
    }

    @Test
    @DisplayName("恢复盲盒订单：链上仍由平台托管 → 退款、奖品恢复 AVAILABLE、订单 FAILED、活动保持 ACTIVE，之后可重新抽取")
    void recoveryRefundsBlindBoxOrderWhenStillPlatform() {
        User creator = approvedCreator("creator");
        User buyer = kycUser("buyer");
        BoxFixture fixture = activeBox(creator, 5_000L, 1);
        long tokenId = fixture.tokenIds().get(0);
        OrderRecord processing = createProcessingBlindBoxOrder(buyer, fixture, "blind-recovery-2");

        doReturn(platform().getChainAddress()).when(chainService).ownerOf(tokenId);
        assertThat(recoveryService.recoverProcessingOrders()).isEqualTo(1);

        OrderRecord order = orderRepository.findById(processing.getId()).orElseThrow();
        assertThat(order.getStatus()).isEqualTo(OrderStatus.FAILED);
        assertThat(balanceOf(buyer.getId())).isEqualTo(1_000_000L);
        assertThat(balanceOf(creator.getId())).isEqualTo(1_000_000L);
        assertThat(balanceOf(platform().getId())).isZero();
        BlindBoxItem item = blindBoxItemRepository.findByTokenId(tokenId).orElseThrow();
        assertThat(item.getStatus()).isEqualTo(BoxItemStatus.AVAILABLE);
        assertThat(item.getDrawnBy()).isNull();
        assertThat(tokenRepository.findByTokenId(tokenId).orElseThrow().getStatus()).isEqualTo(TokenStatus.IN_BLIND_BOX);
        assertThat(blindBoxRepository.findById(fixture.boxId()).orElseThrow().getStatus()).isEqualTo(BoxStatus.ACTIVE);
        assertThat(countRecords(tokenId, TransferType.BLIND_BOX_DRAW)).isZero();

        // 恢复后其他用户可以正常抽取并抽空结束
        User other = kycUser("other");
        doAnswer(inv -> new ChainTxResult(nextTxHash(), 200L)).when(chainService).transfer(anyString(), anyLong(), anyString());
        BlindBoxDtos.DrawResponse draw = blindBoxService.draw(other.getId(), fixture.boxId(), "after-blind-recovery");
        assertThat(draw.status()).isEqualTo(OrderStatus.COMPLETED);
        assertThat(draw.tokenId()).isEqualTo(tokenId);
        assertThat(draw.boxStatus()).isEqualTo(BoxStatus.ENDED);
        assertThat(balanceOf(other.getId())).isEqualTo(1_000_000L - 5_000L);
        assertThat(balanceOf(creator.getId())).isEqualTo(1_000_000L + 4_750L);
        assertThat(balanceOf(platform().getId())).isEqualTo(250L);
    }

    // ------------------------------------------------------------------
    // 私钥解密失败补偿（M1）
    // ------------------------------------------------------------------

    @Test
    @DisplayName("抽取时 platform 私钥解密失败：走与链失败相同补偿（退款、奖品恢复 AVAILABLE、订单 FAILED）并明确报错，不调链")
    void drawDecryptFailureCompensates() {
        User creator = approvedCreator("creator");
        User buyer = kycUser("buyer");
        BoxFixture fixture = activeBox(creator, 5_000L, 1);
        long tokenId = fixture.tokenIds().get(0);
        long platformId = platform().getId();
        String originalKey = jdbcTemplate.queryForObject(
                "SELECT encrypted_private_key FROM users WHERE id = ?", String.class, platformId);
        try {
            // 篡改 platform 的私钥密文，使 decryptPrivateKey 必然失败
            jdbcTemplate.update("UPDATE users SET encrypted_private_key = 'v1:!!!:corrupted' WHERE id = ?", platformId);

            BusinessException ex = expectBusiness(() -> blindBoxService.draw(buyer.getId(), fixture.boxId(), "draw-decrypt-fail"));
            assertThat(ex.getStatus()).isEqualTo(HttpStatus.BAD_GATEWAY);
            assertThat(ex.getCode()).isEqualTo("PLATFORM_SIGNING_KEY_UNAVAILABLE");
            assertThat(ex.getMessage()).contains("款项已退回").contains("奖品已放回奖池");

            // 尚未发出任何链上交易
            verify(chainService, never()).transfer(anyString(), anyLong(), anyString());

            // 订单 FAILED、无 txHash；买家全额退款；创作者与平台无入账
            OrderRecord order = orderRepository.findAll().get(0);
            assertThat(order.getStatus()).isEqualTo(OrderStatus.FAILED);
            assertThat(order.getOrderType()).isEqualTo(OrderType.BLIND_BOX);
            assertThat(order.getTxHash()).isNull();
            assertThat(balanceOf(buyer.getId())).isEqualTo(1_000_000L);
            assertThat(balanceOf(creator.getId())).isEqualTo(1_000_000L);
            assertThat(balanceOf(platformId)).isZero();

            // 奖品恢复 AVAILABLE 并清空抽取人/时间；token 仍由平台托管 IN_BLIND_BOX；活动保持 ACTIVE、剩余 1
            BlindBoxItem item = blindBoxItemRepository.findByTokenId(tokenId).orElseThrow();
            assertThat(item.getStatus()).isEqualTo(BoxItemStatus.AVAILABLE);
            assertThat(item.getDrawnBy()).isNull();
            assertThat(item.getDrawnAt()).isNull();
            Token token = tokenRepository.findByTokenId(tokenId).orElseThrow();
            assertThat(token.getStatus()).isEqualTo(TokenStatus.IN_BLIND_BOX);
            assertThat(token.getOwnerId()).isEqualTo(platformId);
            assertThat(blindBoxRepository.findById(fixture.boxId()).orElseThrow().getStatus()).isEqualTo(BoxStatus.ACTIVE);
            assertThat(blindBoxService.getBoxDetail(fixture.boxId()).remainingItems()).isEqualTo(1);
            assertThat(notificationRepository.findAll()).anySatisfy(n -> {
                assertThat(n.getUserId()).isEqualTo(buyer.getId());
                assertThat(n.getTitle()).isEqualTo("盲盒抽取失败已退款");
            });
        } finally {
            jdbcTemplate.update("UPDATE users SET encrypted_private_key = ? WHERE id = ?", originalKey, platformId);
        }

        // 密钥恢复后可正常重新抽取成功（只扣一次款）
        BlindBoxDtos.DrawResponse retry = blindBoxService.draw(buyer.getId(), fixture.boxId(), "draw-decrypt-retry");
        assertThat(retry.status()).isEqualTo(OrderStatus.COMPLETED);
        assertThat(retry.tokenId()).isEqualTo(tokenId);
        assertThat(retry.boxStatus()).isEqualTo(BoxStatus.ENDED);
        assertThat(balanceOf(buyer.getId())).isEqualTo(1_000_000L - 5_000L);
        assertThat(balanceOf(creator.getId())).isEqualTo(1_000_000L + 4_750L);
        assertThat(balanceOf(platformId)).isEqualTo(250L);
        assertThat(tokenRepository.findByTokenId(tokenId).orElseThrow().getOwnerId()).isEqualTo(buyer.getId());
    }
}
