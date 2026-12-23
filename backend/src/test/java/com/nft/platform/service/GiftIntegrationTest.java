package com.nft.platform.service;

import com.nft.platform.AbstractIntegrationTest;
import com.nft.platform.chain.ChainRevertException;
import com.nft.platform.chain.ChainTxResult;
import com.nft.platform.chain.ChainUnavailableException;
import com.nft.platform.common.BusinessException;
import com.nft.platform.domain.TokenStatus;
import com.nft.platform.domain.TransferType;
import com.nft.platform.dto.TokenDtos;
import com.nft.platform.entity.Series;
import com.nft.platform.entity.Token;
import com.nft.platform.entity.TransferRecord;
import com.nft.platform.entity.User;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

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
 * 验收项 7：转赠后 owner 更新、流转记录新增；LISTED 不可转赠。
 * 另覆盖转赠失败不改库、链不可达时先查链再决定，以及各类参数校验。
 */
class GiftIntegrationTest extends AbstractIntegrationTest {

    /** 准备一份归 owner 所有（OWNED）的藏品：创作者铸造 1 份 → 审核通过 → owner 首购 */
    private Token ownedToken(User creator, User owner, long priceCents) {
        Series series = mintApprovedSeries(creator, priceCents, 1, 10);
        Token token = tokensOf(series).get(0);
        purchaseService.purchase(owner.getId(), new TokenDtos.PurchaseRequest(token.getTokenId(), "setup-buy-" + token.getTokenId()));
        Token owned = reload(token);
        assertThat(owned.getStatus()).isEqualTo(TokenStatus.OWNED);
        assertThat(owned.getOwnerId()).isEqualTo(owner.getId());
        clearInvocations(chainService);
        return owned;
    }

    private long countRecords(long tokenId, TransferType type) {
        return transferRecordRepository.findByTokenIdOrderByIdDesc(tokenId).stream()
                .filter(r -> r.getRecordType() == type).count();
    }

    @Test
    @DisplayName("转赠成功：用转出方私钥链上 transfer 给接收方地址；成功后 owner 更新为接收方，新增 GIFT 流转记录并通知双方")
    void giftTransfersOwnershipAndWritesRecord() {
        User creator = approvedCreator("creator");
        User alice = kycUser("alice");
        User bob = kycUser("bob");
        Token token = ownedToken(creator, alice, 10_000L);
        long tokenId = token.getTokenId();

        TokenDtos.GiftResponse response = tokenService.gift(alice.getId(), token.getId(), "bob");

        assertThat(response.id()).isEqualTo(token.getId());
        assertThat(response.tokenId()).isEqualTo(tokenId);
        assertThat(response.fromUsername()).isEqualTo("alice");
        assertThat(response.toUsername()).isEqualTo("bob");
        assertThat(response.recordType()).isEqualTo(TransferType.GIFT);
        assertThat(response.txHash()).startsWith("0x").hasSize(66);
        assertThat(response.blockNumber()).isEqualTo(200L);
        assertThat(response.status()).isEqualTo(TokenStatus.OWNED);

        // 用 alice 自己的私钥签名，转给 bob 的链上地址
        verify(chainService, times(1)).transfer(eq(walletService.decryptPrivateKey(alice)), eq(tokenId), eq(bob.getChainAddress()));
        verify(chainService, never()).transfer(eq(walletService.decryptPrivateKey(bob)), anyLong(), anyString());

        // owner 更新为 bob，状态仍为 OWNED
        Token after = reload(token);
        assertThat(after.getOwnerId()).isEqualTo(bob.getId());
        assertThat(after.getStatus()).isEqualTo(TokenStatus.OWNED);
        assertThat(after.getResalePriceCents()).isNull();

        // 流转记录新增一条 GIFT（带真实 txHash / blockNumber）
        List<TransferRecord> records = transferRecordRepository.findByTokenIdOrderByIdDesc(tokenId);
        assertThat(records).extracting(TransferRecord::getRecordType)
                .containsExactly(TransferType.GIFT, TransferType.PRIMARY, TransferType.MINT);
        TransferRecord giftRecord = records.get(0);
        assertThat(giftRecord.getFromUserId()).isEqualTo(alice.getId());
        assertThat(giftRecord.getToUserId()).isEqualTo(bob.getId());
        assertThat(giftRecord.getTxHash()).isEqualTo(response.txHash());
        assertThat(giftRecord.getBlockNumber()).isEqualTo(200L);

        // 通知双方
        assertThat(notificationRepository.findAll()).anySatisfy(n -> {
            assertThat(n.getUserId()).isEqualTo(bob.getId());
            assertThat(n.getTitle()).isEqualTo("收到转赠");
        });
        assertThat(notificationRepository.findAll()).anySatisfy(n -> {
            assertThat(n.getUserId()).isEqualTo(alice.getId());
            assertThat(n.getTitle()).isEqualTo("转赠成功");
        });

        // “我的藏品”：bob 能看到，alice 不再看到
        assertThat(tokenService.myTokens(bob.getId())).extracting(TokenDtos.MyTokenView::id).containsExactly(token.getId());
        assertThat(tokenService.myTokens(alice.getId())).isEmpty();

        // 资金没有变化（转赠不涉及余额）：alice 仅在准备数据时首购花费 10,000 分
        assertThat(balanceOf(alice.getId())).isEqualTo(1_000_000L - 10_000L);
        assertThat(balanceOf(bob.getId())).isEqualTo(1_000_000L);
        assertThat(balanceOf(creator.getId())).isEqualTo(1_000_000L + 9_500L);
    }

    @Test
    @DisplayName("LISTED 状态不可转赠（不调链、不改库）；下架恢复 OWNED 后可转赠；IN_BLIND_BOX 同样不可转赠")
    void listedTokenCannotBeGifted() {
        User creator = approvedCreator("creator");
        User alice = kycUser("alice");
        User bob = kycUser("bob");
        Token token = ownedToken(creator, alice, 10_000L);
        long tokenId = token.getTokenId();

        // 挂牌 → LISTED
        tokenService.listForSale(alice.getId(), token.getId(), 20_000L);
        BusinessException listed = expectBusiness(() -> tokenService.gift(alice.getId(), token.getId(), "bob"));
        assertThat(listed.getStatus()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(listed.getCode()).isEqualTo("TOKEN_NOT_GIFTABLE");
        verify(chainService, never()).transfer(anyString(), anyLong(), anyString());
        assertThat(reload(token).getOwnerId()).isEqualTo(alice.getId());
        assertThat(reload(token).getStatus()).isEqualTo(TokenStatus.LISTED);
        assertThat(countRecords(tokenId, TransferType.GIFT)).isZero();

        // 下架恢复 OWNED → 可以转赠
        tokenService.unlist(alice.getId(), token.getId());
        TokenDtos.GiftResponse response = tokenService.gift(alice.getId(), token.getId(), "bob");
        assertThat(response.recordType()).isEqualTo(TransferType.GIFT);
        assertThat(reload(token).getOwnerId()).isEqualTo(bob.getId());
        assertThat(countRecords(tokenId, TransferType.GIFT)).isEqualTo(1);

        // IN_BLIND_BOX 不可转赠：第二份藏品由创作者铸造并审核后入池（owner=platform）
        Series series2 = mintApprovedSeries(creator, 10_000L, 1, 10);
        Token second = tokensOf(series2).get(0);
        var box = blindBoxService.createBox(new com.nft.platform.dto.BlindBoxDtos.CreateBoxRequest("测试盲盒", 5_000L));
        blindBoxService.addItems(box.id(), new com.nft.platform.dto.BlindBoxDtos.AddItemsRequest(List.of(
                new com.nft.platform.dto.BlindBoxDtos.ItemSpec(second.getTokenId(), com.nft.platform.domain.Rarity.RARE))));
        assertThat(reload(second).getStatus()).isEqualTo(TokenStatus.IN_BLIND_BOX);
        // 平台账号不是藏品转出方（平台只是托管持有者）：由创作者尝试转赠 → 不是持有者 403
        BusinessException notOwner = expectBusiness(() -> tokenService.gift(creator.getId(), second.getId(), "bob"));
        assertThat(notOwner.getStatus()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(notOwner.getCode()).isEqualTo("NOT_TOKEN_OWNER");
        // 平台账号（持有者）尝试转赠处于 IN_BLIND_BOX 的藏品 → 409 TOKEN_NOT_GIFTABLE
        BusinessException inBox = expectBusiness(() -> tokenService.gift(platform().getId(), second.getId(), "bob"));
        assertThat(inBox.getStatus()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(inBox.getCode()).isEqualTo("TOKEN_NOT_GIFTABLE");
    }

    @Test
    @DisplayName("转赠校验：接收方不存在 404、转给自己 400、非持有者 403、接收方被禁用 409、藏品不存在 404，均不调链")
    void giftValidation() {
        User creator = approvedCreator("creator");
        User alice = kycUser("alice");
        User bob = kycUser("bob");
        Token token = ownedToken(creator, alice, 10_000L);

        BusinessException noSuchUser = expectBusiness(() -> tokenService.gift(alice.getId(), token.getId(), "ghost"));
        assertThat(noSuchUser.getStatus()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(noSuchUser.getCode()).isEqualTo("RECIPIENT_NOT_FOUND");

        BusinessException self = expectBusiness(() -> tokenService.gift(alice.getId(), token.getId(), "alice"));
        assertThat(self.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(self.getCode()).isEqualTo("CANNOT_GIFT_TO_SELF");

        BusinessException notOwner = expectBusiness(() -> tokenService.gift(bob.getId(), token.getId(), "bob"));
        assertThat(notOwner.getStatus()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(notOwner.getCode()).isEqualTo("NOT_TOKEN_OWNER");

        BusinessException missingToken = expectBusiness(() -> tokenService.gift(alice.getId(), 999_999L, "bob"));
        assertThat(missingToken.getStatus()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(missingToken.getCode()).isEqualTo("TOKEN_NOT_FOUND");

        // 接收方被管理员禁用 → 409
        adminService.setDisabled(admin().getId(), bob.getId(), true);
        BusinessException disabled = expectBusiness(() -> tokenService.gift(alice.getId(), token.getId(), "bob"));
        assertThat(disabled.getStatus()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(disabled.getCode()).isEqualTo("RECIPIENT_DISABLED");

        verify(chainService, never()).transfer(anyString(), anyLong(), anyString());
        assertThat(reload(token).getOwnerId()).isEqualTo(alice.getId());
    }

    @Test
    @DisplayName("转赠时链上明确失败：返回 409，owner、状态、流转记录均不变")
    void giftChainRevertLeavesDatabaseUnchanged() {
        User creator = approvedCreator("creator");
        User alice = kycUser("alice");
        User bob = kycUser("bob");
        Token token = ownedToken(creator, alice, 10_000L);
        long tokenId = token.getTokenId();
        doThrow(new ChainRevertException(1, "execution reverted: not token owner")).when(chainService).transfer(anyString(), anyLong(), anyString());

        BusinessException ex = expectBusiness(() -> tokenService.gift(alice.getId(), token.getId(), "bob"));
        assertThat(ex.getStatus()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(ex.getCode()).isEqualTo("CHAIN_TRANSFER_REJECTED");

        Token after = reload(token);
        assertThat(after.getOwnerId()).isEqualTo(alice.getId());
        assertThat(after.getStatus()).isEqualTo(TokenStatus.OWNED);
        // 抢占 LOCKED 再回滚 OWNED 各使 version + 1，乐观锁版本递增属正常
        assertThat(after.getVersion()).isGreaterThan(token.getVersion());
        assertThat(countRecords(tokenId, TransferType.GIFT)).isZero();
        assertThat(notificationRepository.findAll()).noneSatisfy(n -> assertThat(n.getTitle()).isEqualTo("收到转赠"));
    }

    @Test
    @DisplayName("转赠时链不可达：查链发现已转给接收方 → 补记数据库（txHash 为空，不伪造）；仍是转出方 → 503 且不改库；查链失败 → 503 结果未知")
    void giftChainUnavailableProbesChain() {
        User creator = approvedCreator("creator");
        User alice = kycUser("alice");
        User bob = kycUser("bob");
        Token token = ownedToken(creator, alice, 10_000L);
        long tokenId = token.getTokenId();

        // (a) 链上实际已转给 bob → 补记 GIFT（txHash 留空）
        doThrow(new ChainUnavailableException("receipt timeout")).when(chainService).transfer(anyString(), anyLong(), anyString());
        doReturn(bob.getChainAddress()).when(chainService).ownerOf(tokenId);
        TokenDtos.GiftResponse response = tokenService.gift(alice.getId(), token.getId(), "bob");
        assertThat(response.txHash()).isNull();
        assertThat(response.blockNumber()).isNull();
        assertThat(reload(token).getOwnerId()).isEqualTo(bob.getId());
        TransferRecord giftRecord = transferRecordRepository.findByTokenIdOrderByIdDesc(tokenId).get(0);
        assertThat(giftRecord.getRecordType()).isEqualTo(TransferType.GIFT);
        assertThat(giftRecord.getTxHash()).isNull();
        verify(chainService, times(1)).transfer(anyString(), anyLong(), anyString());

        // (b) 另一份藏品：链不可达且查链确认仍在转出方 → 503 CHAIN_UNAVAILABLE，不改库
        doAnswer(inv -> new ChainTxResult(nextTxHash(), 200L)).when(chainService).transfer(anyString(), anyLong(), anyString());
        Token second = ownedToken(creator, alice, 10_000L);
        doThrow(new ChainUnavailableException("node down")).when(chainService).transfer(anyString(), anyLong(), anyString());
        doReturn(alice.getChainAddress()).when(chainService).ownerOf(second.getTokenId());
        BusinessException sellerStill = expectBusiness(() -> tokenService.gift(alice.getId(), second.getId(), "bob"));
        assertThat(sellerStill.getStatus()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(sellerStill.getCode()).isEqualTo("CHAIN_UNAVAILABLE");
        assertThat(reload(second).getOwnerId()).isEqualTo(alice.getId());
        assertThat(countRecords(second.getTokenId(), TransferType.GIFT)).isZero();

        // (c) 查链也失败 → 503 CHAIN_STATUS_UNKNOWN，保持 LOCKED 等待对账，不改归属
        doThrow(new ChainUnavailableException("still down")).when(chainService).ownerOf(second.getTokenId());
        BusinessException unknown = expectBusiness(() -> tokenService.gift(alice.getId(), second.getId(), "bob"));
        assertThat(unknown.getStatus()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(unknown.getCode()).isEqualTo("CHAIN_STATUS_UNKNOWN");
        Token stillLocked = reload(second);
        assertThat(stillLocked.getStatus()).isEqualTo(TokenStatus.LOCKED);
        assertThat(stillLocked.getOwnerId()).isEqualTo(alice.getId());
        assertThat(countRecords(second.getTokenId(), TransferType.GIFT)).isZero();

        // (c2) 启动对账：链恢复且 ownerOf 确认仍在 alice → 恢复 OWNED；之后可重试转赠成功
        doReturn(alice.getChainAddress()).when(chainService).ownerOf(second.getTokenId());
        assertThat(recoveryService.recoverProcessingOrders()).isEqualTo(1);
        Token recovered = reload(second);
        assertThat(recovered.getStatus()).isEqualTo(TokenStatus.OWNED);
        assertThat(recovered.getOwnerId()).isEqualTo(alice.getId());

        // (d) 链恢复后重试成功
        doAnswer(inv -> new ChainTxResult(nextTxHash(), 200L)).when(chainService).transfer(anyString(), anyLong(), anyString());
        TokenDtos.GiftResponse retried = tokenService.gift(alice.getId(), second.getId(), "bob");
        assertThat(retried.txHash()).startsWith("0x");
        assertThat(reload(second).getOwnerId()).isEqualTo(bob.getId());
    }

    @Test
    @DisplayName("转赠与挂牌并发：只有一方成功，另一方 409；最终链上转移与数据库归属/状态一致")
    void concurrentGiftAndListOnlyOneSucceeds() throws Exception {
        User creator = approvedCreator("creator");
        User alice = kycUser("alice");
        User bob = kycUser("bob");
        Token token = ownedToken(creator, alice, 10_000L);
        long tokenId = token.getTokenId();
        clearInvocations(chainService);

        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Future<Object> giftFuture = pool.submit(() -> {
                ready.countDown();
                start.await();
                try {
                    return tokenService.gift(alice.getId(), token.getId(), "bob");
                } catch (BusinessException e) {
                    return e;
                }
            });
            Future<Object> listFuture = pool.submit(() -> {
                ready.countDown();
                start.await();
                try {
                    return tokenService.listForSale(alice.getId(), token.getId(), 20_000L);
                } catch (BusinessException e) {
                    return e;
                }
            });
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            Object giftOutcome = giftFuture.get(30, TimeUnit.SECONDS);
            Object listOutcome = listFuture.get(30, TimeUnit.SECONDS);

            boolean giftSucceeded = giftOutcome instanceof TokenDtos.GiftResponse;
            boolean listSucceeded = listOutcome instanceof TokenDtos.MyTokenView;
            assertThat(giftSucceeded).isNotEqualTo(listSucceeded);

            if (giftSucceeded) {
                assertThat(listOutcome).isInstanceOf(BusinessException.class);
                BusinessException listFailure = (BusinessException) listOutcome;
                // 并发下挂牌方可能读到 LOCKED/LISTED 已变化（409），也可能在转赠定稿后读到已非持有者（403）
                assertThat(listFailure.getStatus()).isIn(HttpStatus.CONFLICT, HttpStatus.FORBIDDEN);
                Token after = reload(token);
                assertThat(after.getStatus()).isEqualTo(TokenStatus.OWNED);
                assertThat(after.getOwnerId()).isEqualTo(bob.getId());
                assertThat(after.getResalePriceCents()).isNull();
                // 链上只转了一次，且转给的是 bob（与库一致）
                verify(chainService, times(1)).transfer(eq(walletService.decryptPrivateKey(alice)), eq(tokenId),
                        eq(bob.getChainAddress()));
            } else {
                assertThat(listOutcome).isInstanceOf(TokenDtos.MyTokenView.class);
                assertThat(giftOutcome).isInstanceOf(BusinessException.class);
                BusinessException giftFailure = (BusinessException) giftOutcome;
                assertThat(giftFailure.getStatus()).isEqualTo(HttpStatus.CONFLICT);
                Token after = reload(token);
                assertThat(after.getStatus()).isEqualTo(TokenStatus.LISTED);
                assertThat(after.getOwnerId()).isEqualTo(alice.getId());
                assertThat(after.getResalePriceCents()).isEqualTo(20_000L);
                // 挂牌方胜出：没有发起任何链上转移，链上与库均仍是 alice
                verify(chainService, never()).transfer(anyString(), anyLong(), anyString());
                assertThat(countRecords(tokenId, TransferType.GIFT)).isZero();
            }
            // 无残留锁定意图
            assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM token_lock_intents", Long.class)).isZero();
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName("转赠结果未知保持 LOCKED；启动对账按链上 ownerOf：仍是发送方→OWNED 发送方，已转接收方→OWNED 接收方（txHash 空不伪造）；链不可用保持 LOCKED")
    void giftUnknownKeepsLockedAndRecoveryRestoresByChainOwner() {
        User creator = approvedCreator("creator");
        User alice = kycUser("alice");
        User bob = kycUser("bob");
        Token t1 = ownedToken(creator, alice, 10_000L);
        Token t2 = ownedToken(creator, alice, 10_000L);

        // 两次转赠都链超时且探测失败 → 保持 LOCKED，不写流转记录、不改归属
        doThrow(new ChainUnavailableException("timeout")).when(chainService).transfer(anyString(), anyLong(), anyString());
        doThrow(new ChainUnavailableException("probe down")).when(chainService).ownerOf(t1.getTokenId());
        doThrow(new ChainUnavailableException("probe down")).when(chainService).ownerOf(t2.getTokenId());
        BusinessException e1 = expectBusiness(() -> tokenService.gift(alice.getId(), t1.getId(), "bob"));
        assertThat(e1.getStatus()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(e1.getCode()).isEqualTo("CHAIN_STATUS_UNKNOWN");
        BusinessException e2 = expectBusiness(() -> tokenService.gift(alice.getId(), t2.getId(), "bob"));
        assertThat(e2.getCode()).isEqualTo("CHAIN_STATUS_UNKNOWN");
        for (Token t : List.of(t1, t2)) {
            Token locked = reload(t);
            assertThat(locked.getStatus()).isEqualTo(TokenStatus.LOCKED);
            assertThat(locked.getOwnerId()).isEqualTo(alice.getId());
            assertThat(countRecords(t.getTokenId(), TransferType.GIFT)).isZero();
        }

        // 链仍不可用：对账不乱改，保持 LOCKED
        assertThat(recoveryService.recoverProcessingOrders()).isZero();
        assertThat(reload(t1).getStatus()).isEqualTo(TokenStatus.LOCKED);
        assertThat(reload(t2).getStatus()).isEqualTo(TokenStatus.LOCKED);

        // 链恢复：t1 链上仍归发送方 alice → OWNED alice；t2 链上已归接收方 bob → OWNED bob 并补写 GIFT 记录
        doReturn(alice.getChainAddress()).when(chainService).ownerOf(t1.getTokenId());
        doReturn(bob.getChainAddress()).when(chainService).ownerOf(t2.getTokenId());
        assertThat(recoveryService.recoverProcessingOrders()).isEqualTo(2);

        Token after1 = reload(t1);
        assertThat(after1.getStatus()).isEqualTo(TokenStatus.OWNED);
        assertThat(after1.getOwnerId()).isEqualTo(alice.getId());
        assertThat(countRecords(t1.getTokenId(), TransferType.GIFT)).isZero();

        Token after2 = reload(t2);
        assertThat(after2.getStatus()).isEqualTo(TokenStatus.OWNED);
        assertThat(after2.getOwnerId()).isEqualTo(bob.getId());
        TransferRecord giftRecord = transferRecordRepository.findByTokenIdOrderByIdDesc(t2.getTokenId()).get(0);
        assertThat(giftRecord.getRecordType()).isEqualTo(TransferType.GIFT);
        assertThat(giftRecord.getFromUserId()).isEqualTo(alice.getId());
        assertThat(giftRecord.getToUserId()).isEqualTo(bob.getId());
        assertThat(giftRecord.getTxHash()).isNull();
        assertThat(giftRecord.getBlockNumber()).isNull();
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM token_lock_intents", Long.class)).isZero();

        // 幂等：再次对账无事可做
        assertThat(recoveryService.recoverProcessingOrders()).isZero();
    }

    @Test
    @DisplayName("启动对账兜底：无锁定意图的遗留 LOCKED token 也按链上 ownerOf 确定归属，链不可用时保持 LOCKED")
    void startupRecoveryHandlesLockedTokenWithoutIntent() {
        User creator = approvedCreator("creator");
        User alice = kycUser("alice");
        User bob = kycUser("bob");
        Token token = ownedToken(creator, alice, 10_000L);
        long tokenId = token.getTokenId();
        jdbcTemplate.update("UPDATE tokens SET status = 'LOCKED', version = version + 1 WHERE id = ?", token.getId());

        // 链不可用 → 保持 LOCKED
        doThrow(new ChainUnavailableException("down")).when(chainService).ownerOf(tokenId);
        assertThat(recoveryService.recoverProcessingOrders()).isZero();
        assertThat(reload(token).getStatus()).isEqualTo(TokenStatus.LOCKED);

        // 链上已是已知用户 bob → 恢复为 OWNED bob 并补 GIFT 记录（txHash 空）
        doReturn(bob.getChainAddress()).when(chainService).ownerOf(tokenId);
        assertThat(recoveryService.recoverProcessingOrders()).isEqualTo(1);
        Token after = reload(token);
        assertThat(after.getStatus()).isEqualTo(TokenStatus.OWNED);
        assertThat(after.getOwnerId()).isEqualTo(bob.getId());
        TransferRecord record = transferRecordRepository.findByTokenIdOrderByIdDesc(tokenId).get(0);
        assertThat(record.getRecordType()).isEqualTo(TransferType.GIFT);
        assertThat(record.getTxHash()).isNull();
    }
}
