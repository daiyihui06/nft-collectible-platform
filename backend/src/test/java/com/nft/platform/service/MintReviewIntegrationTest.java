package com.nft.platform.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nft.platform.AbstractIntegrationTest;
import com.nft.platform.chain.ChainRevertException;
import com.nft.platform.chain.ChainUnavailableException;
import com.nft.platform.chain.MintTxResult;
import com.nft.platform.common.BusinessException;
import com.nft.platform.domain.CreatorStatus;
import com.nft.platform.domain.ReviewStatus;
import com.nft.platform.domain.TokenStatus;
import com.nft.platform.domain.TransferType;
import com.nft.platform.dto.AdminDtos;
import com.nft.platform.dto.CreatorDtos;
import com.nft.platform.dto.MarketDtos;
import com.nft.platform.entity.Series;
import com.nft.platform.entity.Token;
import com.nft.platform.entity.TransferRecord;
import com.nft.platform.entity.User;
import com.nft.platform.ipfs.IpfsUnavailableException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockMultipartFile;

import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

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
 * 验收项 6（铸造发行量 3 份得到 3 个 tokenId，审核前不可买，通过后可买，驳回后不可买不可转）、
 * 验收项 9 的一部分（未审核创作者铸造被拒绝）以及 IPFS / 链上失败不留假成功的集成测试。
 *
 * <p>运行在真实 MySQL 8 上（见 application-test.yml）；ChainService 与 IpfsService 为 mock。</p>
 */
class MintReviewIntegrationTest extends AbstractIntegrationTest {

    @Autowired
    private ObjectMapper testObjectMapper;

    // ------------------------------------------------------------------
    // 铸造：3 份 → 3 个 tokenId → 待审核
    // ------------------------------------------------------------------

    @Test
    @DisplayName("铸造 3 份：图片与元数据依次进 IPFS 并 pin，逐份用创作者私钥上链，得到 3 个不同 tokenId，状态 PENDING_REVIEW")
    void mintThreeEditionsCreatesThreeTokenIdsAndEntersPendingReview() throws Exception {
        User creator = approvedCreator("creator1");
        String creatorPrivateKey = walletService.decryptPrivateKey(creator);

        CreatorDtos.CreatorSeriesView view = mintService.mint(creator.getId(), pngFile(), "星际漫游", "数字艺术",
                "三份限量版", 10_000L, 3, 10);

        // 系列与藏品状态
        assertThat(view.reviewStatus()).isEqualTo(ReviewStatus.PENDING);
        assertThat(view.editionCount()).isEqualTo(3);
        assertThat(view.priceCents()).isEqualTo(10_000L);
        assertThat(view.royaltyPercent()).isEqualTo(10);
        assertThat(view.tokens()).hasSize(3);
        Set<Long> tokenIds = view.tokens().stream().map(MarketDtos.TokenBrief::tokenId).collect(Collectors.toSet());
        assertThat(tokenIds).hasSize(3).doesNotContainNull();
        assertThat(view.tokens()).allSatisfy(t -> assertThat(t.status()).isEqualTo(TokenStatus.PENDING_REVIEW));
        assertThat(view.metadataHash()).matches("^0x[0-9a-f]{64}$");
        assertThat(view.imageCid()).startsWith("bafy");
        assertThat(view.metadataCid()).startsWith("bafy").isNotEqualTo(view.imageCid());

        // IPFS：先图片、后元数据 JSON，各一次 add+pin
        ArgumentCaptor<byte[]> contentCaptor = ArgumentCaptor.forClass(byte[].class);
        ArgumentCaptor<String> filenameCaptor = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> typeCaptor = ArgumentCaptor.forClass(String.class);
        verify(ipfsService, times(2)).addAndPin(contentCaptor.capture(), filenameCaptor.capture(), typeCaptor.capture());
        assertThat(filenameCaptor.getAllValues()).containsExactly("image.png", "metadata.json");
        assertThat(typeCaptor.getAllValues()).containsExactly("image/png", "application/json");
        assertThat(contentCaptor.getAllValues().get(0)).isEqualTo(PNG_BYTES);
        JsonNode metadata = testObjectMapper.readTree(new String(contentCaptor.getAllValues().get(1), StandardCharsets.UTF_8));
        assertThat(metadata.get("name").asText()).isEqualTo("星际漫游");
        assertThat(metadata.get("description").asText()).isEqualTo("三份限量版");
        assertThat(metadata.get("imageCid").asText()).isEqualTo(view.imageCid());
        assertThat(metadata.get("image").asText()).isEqualTo("ipfs://" + view.imageCid());
        assertThat(metadata.get("creator").get("username").asText()).isEqualTo("creator1");
        assertThat(metadata.get("creator").get("chainAddress").asText()).isEqualTo(creator.getChainAddress());
        // SHA-256 与元数据 JSON 字节一致
        assertThat(view.metadataHash()).isEqualTo("0x" + HexFormat.of().formatHex(
                java.security.MessageDigest.getInstance("SHA-256").digest(contentCaptor.getAllValues().get(1))));

        // 链上：逐份用创作者本人私钥调用 mint(metadataHash, metadataCid)
        ArgumentCaptor<String> keyCaptor = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<byte[]> hashCaptor = ArgumentCaptor.forClass(byte[].class);
        ArgumentCaptor<String> cidCaptor = ArgumentCaptor.forClass(String.class);
        verify(chainService, times(3)).mint(keyCaptor.capture(), hashCaptor.capture(), cidCaptor.capture());
        assertThat(keyCaptor.getAllValues()).containsOnly(creatorPrivateKey);
        assertThat(creatorPrivateKey).matches("^[0-9a-f]{64}$");
        assertThat(hashCaptor.getAllValues()).allSatisfy(hash -> {
            assertThat(hash).hasSize(32);
            assertThat("0x" + HexFormat.of().formatHex(hash)).isEqualTo(view.metadataHash());
        });
        assertThat(cidCaptor.getAllValues()).containsOnly(view.metadataCid());

        // 流转记录：每份一条 MINT，带真实 txHash / blockNumber
        List<TransferRecord> records = transferRecordRepository.findAll();
        assertThat(records).hasSize(3);
        assertThat(records).allSatisfy(r -> {
            assertThat(r.getRecordType()).isEqualTo(TransferType.MINT);
            assertThat(r.getFromUserId()).isNull();
            assertThat(r.getToUserId()).isEqualTo(creator.getId());
            assertThat(r.getTxHash()).startsWith("0x");
            assertThat(r.getBlockNumber()).isNotNull();
        });
        assertThat(records.stream().map(TransferRecord::getTokenId).collect(Collectors.toSet())).isEqualTo(tokenIds);

        // 通知创作者“已提交审核”
        assertThat(notificationRepository.findAll()).anySatisfy(n -> {
            assertThat(n.getUserId()).isEqualTo(creator.getId());
            assertThat(n.getTitle()).contains("提交审核");
        });

        // 数据库落库状态
        Series series = seriesRepository.findById(view.id()).orElseThrow();
        assertThat(series.getReviewStatus()).isEqualTo(ReviewStatus.PENDING);
        List<Token> tokens = tokensOf(series);
        assertThat(tokens).hasSize(3);
        assertThat(tokens).allSatisfy(t -> {
            assertThat(t.getStatus()).isEqualTo(TokenStatus.PENDING_REVIEW);
            assertThat(t.getOwnerId()).isEqualTo(creator.getId());
            assertThat(t.getTokenId()).isNotNull();
        });
    }

    // ------------------------------------------------------------------
    // 审核前不可买 → 审核通过后可买
    // ------------------------------------------------------------------

    @Test
    @DisplayName("审核前购买被拒且不扣款；管理员审核通过后藏品变为 ON_SALE，可正常购买并按 95%/5% 分账")
    void mintedTokensCannotBeBoughtBeforeReviewAndBuyableAfterApproval() {
        User creator = approvedCreator("creator2");
        User buyer = kycUser("buyer2");
        Series series = mintSeries(creator, 10_000L, 3, 10);
        List<Token> tokens = tokensOf(series);
        long firstTokenId = tokens.get(0).getTokenId();
        long buyerBalance = balanceOf(buyer.getId());
        long creatorBalance = balanceOf(creator.getId());
        long platformBalance = balanceOf(platform().getId());

        // 未审核的系列不出现在集市
        assertThat(marketService.listSeries(null, null, "newest", 0, 10).totalElements()).isZero();

        // 审核前购买：409，不扣款、不建订单、不调链
        BusinessException beforeReview = expectBusiness(() ->
                purchaseService.purchase(buyer.getId(), new com.nft.platform.dto.TokenDtos.PurchaseRequest(firstTokenId, "key-before-review")));
        assertThat(beforeReview.getStatus()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(beforeReview.getCode()).isEqualTo("TOKEN_NOT_ON_SALE");
        assertThat(balanceOf(buyer.getId())).isEqualTo(buyerBalance);
        assertThat(orderRepository.count()).isZero();
        verify(chainService, never()).transfer(anyString(), anyLong(), anyString());

        // 管理员审核通过：series=APPROVED，tokens PENDING_REVIEW → ON_SALE
        CreatorDtos.CreatorSeriesView reviewed = reviewService.reviewSeries(admin().getId(),
                new AdminDtos.SeriesReviewRequest(series.getId(), true, "通过"));
        assertThat(reviewed.reviewStatus()).isEqualTo(ReviewStatus.APPROVED);
        assertThat(reviewed.tokens()).hasSize(3).allSatisfy(t -> assertThat(t.status()).isEqualTo(TokenStatus.ON_SALE));
        assertThat(notificationRepository.findAll()).anySatisfy(n -> {
            assertThat(n.getUserId()).isEqualTo(creator.getId());
            assertThat(n.getTitle()).contains("审核通过");
        });

        // 通过后出现在集市
        assertThat(marketService.listSeries(null, null, "newest", 0, 10).totalElements()).isEqualTo(1);

        // 通过后可买：10000 分 → 创作者 9500、平台 500
        var result = purchaseService.purchase(buyer.getId(),
                new com.nft.platform.dto.TokenDtos.PurchaseRequest(firstTokenId, "key-after-review"));
        assertThat(result.status()).isEqualTo(com.nft.platform.domain.OrderStatus.COMPLETED);
        assertThat(result.txHash()).isNotNull().startsWith("0x");
        assertThat(result.amountCents()).isEqualTo(10_000L);
        assertThat(result.feeCents()).isEqualTo(500L);
        assertThat(result.royaltyCents()).isZero();
        assertThat(result.sellerIncomeCents()).isEqualTo(9_500L);

        assertThat(balanceOf(buyer.getId())).isEqualTo(buyerBalance - 10_000L);
        assertThat(balanceOf(creator.getId())).isEqualTo(creatorBalance + 9_500L);
        assertThat(balanceOf(platform().getId())).isEqualTo(platformBalance + 500L);

        Token sold = reload(tokens.get(0));
        assertThat(sold.getStatus()).isEqualTo(TokenStatus.OWNED);
        assertThat(sold.getOwnerId()).isEqualTo(buyer.getId());

        // 其余两份仍可售
        assertThat(tokensOf(series)).filteredOn(t -> t.getStatus() == TokenStatus.ON_SALE).hasSize(2);
    }

    // ------------------------------------------------------------------
    // 审核驳回：不可买、不可转赠、不可挂牌
    // ------------------------------------------------------------------

    @Test
    @DisplayName("审核驳回后 series/tokens 变为 REJECTED：不可购买、不可转赠、不可挂牌，也不能重复审核")
    void rejectedSeriesCannotBeBoughtGiftedOrListed() {
        User creator = approvedCreator("creator3");
        User buyer = kycUser("buyer3");
        Series series = mintSeries(creator, 10_000L, 2, 10);
        List<Token> tokens = tokensOf(series);
        long tokenId = tokens.get(0).getTokenId();
        Long tokenPk = tokens.get(0).getId();

        CreatorDtos.CreatorSeriesView rejected = reviewService.reviewSeries(admin().getId(),
                new AdminDtos.SeriesReviewRequest(series.getId(), false, "图片违规"));
        assertThat(rejected.reviewStatus()).isEqualTo(ReviewStatus.REJECTED);
        assertThat(rejected.tokens()).allSatisfy(t -> assertThat(t.status()).isEqualTo(TokenStatus.REJECTED));
        assertThat(notificationRepository.findAll()).anySatisfy(n -> {
            assertThat(n.getUserId()).isEqualTo(creator.getId());
            assertThat(n.getTitle()).contains("驳回");
            assertThat(n.getContent()).contains("图片违规");
        });

        long buyerBalance = balanceOf(buyer.getId());

        BusinessException buy = expectBusiness(() ->
                purchaseService.purchase(buyer.getId(), new com.nft.platform.dto.TokenDtos.PurchaseRequest(tokenId, "rejected-buy")));
        assertThat(buy.getStatus()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(buy.getCode()).isEqualTo("TOKEN_NOT_ON_SALE");
        assertThat(balanceOf(buyer.getId())).isEqualTo(buyerBalance);
        assertThat(orderRepository.count()).isZero();

        BusinessException gift = expectBusiness(() -> tokenService.gift(creator.getId(), tokenPk, buyer.getUsername()));
        assertThat(gift.getStatus()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(gift.getCode()).isEqualTo("TOKEN_NOT_GIFTABLE");

        BusinessException list = expectBusiness(() -> tokenService.listForSale(creator.getId(), tokenPk, 5_000L));
        assertThat(list.getStatus()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(list.getCode()).isEqualTo("TOKEN_NOT_LISTABLE");

        BusinessException reviewAgain = expectBusiness(() -> reviewService.reviewSeries(admin().getId(),
                new AdminDtos.SeriesReviewRequest(series.getId(), true, "再次审核")));
        assertThat(reviewAgain.getStatus()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(reviewAgain.getCode()).isEqualTo("SERIES_NOT_PENDING");

        verify(chainService, never()).transfer(anyString(), anyLong(), anyString());
        // 驳回后不出现在集市，也不可公开查看
        assertThat(marketService.listSeries(null, null, "newest", 0, 10).totalElements()).isZero();
        BusinessException detail = expectBusiness(() -> marketService.getSeriesDetail(series.getId()));
        assertThat(detail.getStatus()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    // ------------------------------------------------------------------
    // 未审核创作者铸造被拒绝（验收项 9 的一部分）
    // ------------------------------------------------------------------

    @Test
    @DisplayName("未审核创作者（NONE / PENDING / REJECTED）铸造被拒绝，不调用 IPFS 与链；审核通过后才可铸造")
    void unapprovedCreatorCannotMintUntilApplicationApproved() {
        User applicant = kycUser("applicant1");
        long balanceBefore = balanceOf(applicant.getId());

        // NONE：直接拒绝
        BusinessException none = expectBusiness(() -> mintService.mint(applicant.getId(), pngFile(), "无资格", "分类", "描述",
                10_000L, 1, 10));
        assertThat(none.getStatus()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(none.getCode()).isEqualTo("CREATOR_NOT_APPROVED");
        verify(ipfsService, never()).addAndPin(any(byte[].class), anyString(), anyString());
        verify(chainService, never()).mint(anyString(), any(byte[].class), anyString());
        assertThat(seriesRepository.count()).isZero();

        // 提交申请 → PENDING：仍不可铸造；重复申请 409
        CreatorDtos.ApplicationView application = creatorService.apply(applicant.getId(), "希望发布原创数字作品");
        assertThat(application.status()).isEqualTo(com.nft.platform.domain.ApplicationStatus.PENDING);
        assertThat(reload(applicant).getCreatorStatus()).isEqualTo(CreatorStatus.PENDING);

        BusinessException duplicateApply = expectBusiness(() -> creatorService.apply(applicant.getId(), "重复申请"));
        assertThat(duplicateApply.getStatus()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(duplicateApply.getCode()).isEqualTo("CREATOR_APPLICATION_PENDING");

        BusinessException pending = expectBusiness(() -> mintService.mint(applicant.getId(), pngFile(), "还在审核", "分类", "描述",
                10_000L, 1, 10));
        assertThat(pending.getStatus()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(pending.getCode()).isEqualTo("CREATOR_NOT_APPROVED");

        // 管理员通过申请 → APPROVED → 可铸造
        CreatorDtos.ApplicationView approved = reviewService.reviewCreatorApplication(admin().getId(),
                new AdminDtos.CreatorApplicationReviewRequest(application.id(), true, "通过"));
        assertThat(approved.status()).isEqualTo(com.nft.platform.domain.ApplicationStatus.APPROVED);
        assertThat(reload(applicant).getCreatorStatus()).isEqualTo(CreatorStatus.APPROVED);
        assertThat(notificationRepository.findAll()).anySatisfy(n -> {
            assertThat(n.getUserId()).isEqualTo(applicant.getId());
            assertThat(n.getTitle()).contains("创作者申请通过");
        });

        CreatorDtos.CreatorSeriesView minted = mintService.mint(applicant.getId(), pngFile(), "第一件作品", "分类", "描述",
                10_000L, 1, 10);
        assertThat(minted.reviewStatus()).isEqualTo(ReviewStatus.PENDING);
        assertThat(minted.tokens()).hasSize(1);
        assertThat(balanceOf(applicant.getId())).isEqualTo(balanceBefore); // 铸造不扣余额（测试网由创作者自付 gas 的设定不在本演示范围）

        // 另一位申请者被驳回：creatorStatus=REJECTED，不可铸造，但可重新申请
        User other = kycUser("applicant2");
        CreatorDtos.ApplicationView otherApp = creatorService.apply(other.getId(), "申请");
        reviewService.reviewCreatorApplication(admin().getId(),
                new AdminDtos.CreatorApplicationReviewRequest(otherApp.id(), false, "资料不全"));
        assertThat(reload(other).getCreatorStatus()).isEqualTo(CreatorStatus.REJECTED);
        BusinessException rejectedMint = expectBusiness(() -> mintService.mint(other.getId(), pngFile(), "被驳回", "分类", "描述",
                10_000L, 1, 10));
        assertThat(rejectedMint.getCode()).isEqualTo("CREATOR_NOT_APPROVED");
        assertThat(creatorService.apply(other.getId(), "补充资料后重新申请").status())
                .isEqualTo(com.nft.platform.domain.ApplicationStatus.PENDING);
    }

    // ------------------------------------------------------------------
    // 铸造中途失败：保留已铸份记录但不可售
    // ------------------------------------------------------------------

    @Test
    @DisplayName("铸造第 2 份时链上回执失败：系列与全部藏品标记 FAILED，已铸 1 份保留 tokenId 与 MINT 记录但不可购买，接口返回 502 MINT_FAILED")
    void mintFailureMidwayMarksSeriesFailedAndKeepsMintedRecords() {
        User creator = approvedCreator("creator4");
        User buyer = kycUser("buyer4");
        doReturn(new MintTxResult(nextTxHash(), 301L, 5001L)).doThrow(new ChainRevertException(1, "execution reverted: mint failed")).when(chainService).mint(anyString(), any(byte[].class), anyString());

        BusinessException ex = expectBusiness(() -> mintService.mint(creator.getId(), pngFile(), "会失败的系列", "分类",
                "第 2 份失败", 10_000L, 3, 5));
        assertThat(ex.getStatus()).isEqualTo(HttpStatus.BAD_GATEWAY);
        assertThat(ex.getCode()).isEqualTo("MINT_FAILED");
        assertThat(ex.getMessage()).contains("2/3").contains("已成功铸造 1 份").contains("FAILED");
        verify(chainService, times(2)).mint(anyString(), any(byte[].class), anyString());

        Series series = seriesRepository.findAll().get(0);
        assertThat(series.getReviewStatus()).isEqualTo(ReviewStatus.FAILED);
        List<Token> tokens = tokensOf(series);
        assertThat(tokens).hasSize(3);
        assertThat(tokens).allSatisfy(t -> assertThat(t.getStatus()).isEqualTo(TokenStatus.FAILED));
        // 仅第 1 份成功回填 tokenId
        assertThat(tokens.stream().filter(t -> t.getTokenId() != null).toList())
                .singleElement().satisfies(t -> assertThat(t.getTokenId()).isEqualTo(5001L));
        // 已铸份保留 MINT 流转记录
        List<TransferRecord> records = transferRecordRepository.findAll();
        assertThat(records).singleElement().satisfies(r -> {
            assertThat(r.getRecordType()).isEqualTo(TransferType.MINT);
            assertThat(r.getTokenId()).isEqualTo(5001L);
            assertThat(r.getTxHash()).startsWith("0x");
        });
        assertThat(notificationRepository.findAll()).anySatisfy(n -> {
            assertThat(n.getUserId()).isEqualTo(creator.getId());
            assertThat(n.getTitle()).contains("铸造失败");
        });

        // 已铸份不可购买、不进集市
        long buyerBalance = balanceOf(buyer.getId());
        BusinessException buy = expectBusiness(() -> purchaseService.purchase(buyer.getId(),
                new com.nft.platform.dto.TokenDtos.PurchaseRequest(5001L, "failed-mint-buy")));
        assertThat(buy.getStatus()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(buy.getCode()).isEqualTo("TOKEN_NOT_ON_SALE");
        assertThat(balanceOf(buyer.getId())).isEqualTo(buyerBalance);
        assertThat(orderRepository.count()).isZero();
        assertThat(marketService.listSeries(null, null, "newest", 0, 10).totalElements()).isZero();
    }

    // ------------------------------------------------------------------
    // IPFS 失败：503，不落库
    // ------------------------------------------------------------------

    @Test
    @DisplayName("IPFS 不可用（图片或元数据 add/pin 失败）：抛出 IpfsUnavailableException（接口层统一映射为 503 IPFS_UNAVAILABLE），不写数据库、不调链")
    void mintWhenIpfsUnavailableFailsWithoutPersisting() {
        User creator = approvedCreator("creator5");
        doThrow(new IpfsUnavailableException("IPFS 节点不可达")).when(ipfsService).addAndPin(any(byte[].class), anyString(), anyString());

        IpfsUnavailableException ex = org.assertj.core.api.Assertions.catchThrowableOfType(
                () -> mintService.mint(creator.getId(), pngFile(), "IPFS 故障", "分类", "描述", 10_000L, 2, 10),
                IpfsUnavailableException.class);
        assertThat(ex).isNotNull().hasMessageContaining("IPFS 节点不可达");
        assertThat(seriesRepository.count()).isZero();
        assertThat(tokenRepository.count()).isZero();
        verify(chainService, never()).mint(anyString(), any(byte[].class), anyString());

        // 图片成功但元数据 pin 失败：同样不落库、不调链
        doReturn("bafybeig-image-only").doThrow(new IpfsUnavailableException("pin 失败")).when(ipfsService).addAndPin(any(byte[].class), anyString(), anyString());
        IpfsUnavailableException ex2 = org.assertj.core.api.Assertions.catchThrowableOfType(
                () -> mintService.mint(creator.getId(), pngFile(), "元数据失败", "分类", "描述", 10_000L, 1, 10),
                IpfsUnavailableException.class);
        assertThat(ex2).isNotNull().hasMessageContaining("pin 失败");
        assertThat(seriesRepository.count()).isZero();
        assertThat(tokenRepository.count()).isZero();
        verify(ipfsService, times(3)).addAndPin(any(byte[].class), anyString(), anyString());
        verify(chainService, never()).mint(anyString(), any(byte[].class), anyString());
    }

    // ------------------------------------------------------------------
    // 参数与图片校验
    // ------------------------------------------------------------------

    @Test
    @DisplayName("铸造参数校验：非图片内容 / 伪造类型 / 发行量越界 / 版税越界 / 价格为 0 均返回 400，且不触发 IPFS 与链")
    void mintRejectsInvalidImageAndParameters() {
        User creator = approvedCreator("creator6");

        MockMultipartFile fakePng = new MockMultipartFile("image", "evil.png", "image/png",
                "not an image at all".getBytes(StandardCharsets.UTF_8));
        BusinessException badMagic = expectBusiness(() -> mintService.mint(creator.getId(), fakePng, "假图片", "分类", "描述",
                10_000L, 1, 10));
        assertThat(badMagic.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(badMagic.getCode()).isEqualTo("INVALID_IMAGE_TYPE");

        MockMultipartFile wrongType = new MockMultipartFile("image", "cover.png", "text/plain", PNG_BYTES);
        BusinessException badType = expectBusiness(() -> mintService.mint(creator.getId(), wrongType, "类型不符", "分类", "描述",
                10_000L, 1, 10));
        assertThat(badType.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(badType.getCode()).isEqualTo("INVALID_IMAGE_TYPE");

        BusinessException mismatch = expectBusiness(() -> mintService.mint(creator.getId(),
                new MockMultipartFile("image", "cover.jpg", "image/jpeg", PNG_BYTES), "声明与内容不一致", "分类", "描述",
                10_000L, 1, 10));
        assertThat(mismatch.getCode()).isEqualTo("INVALID_IMAGE_TYPE");

        BusinessException zeroEdition = expectBusiness(() -> mintService.mint(creator.getId(), pngFile(), "发行量为0", "分类", "描述",
                10_000L, 0, 10));
        assertThat(zeroEdition.getCode()).isEqualTo("VALIDATION_ERROR");
        BusinessException tooMany = expectBusiness(() -> mintService.mint(creator.getId(), pngFile(), "发行量11", "分类", "描述",
                10_000L, 11, 10));
        assertThat(tooMany.getCode()).isEqualTo("VALIDATION_ERROR");
        BusinessException royalty = expectBusiness(() -> mintService.mint(creator.getId(), pngFile(), "版税21", "分类", "描述",
                10_000L, 1, 21));
        assertThat(royalty.getCode()).isEqualTo("VALIDATION_ERROR");
        BusinessException negativeRoyalty = expectBusiness(() -> mintService.mint(creator.getId(), pngFile(), "版税-1", "分类", "描述",
                10_000L, 1, -1));
        assertThat(negativeRoyalty.getCode()).isEqualTo("VALIDATION_ERROR");
        BusinessException zeroPrice = expectBusiness(() -> mintService.mint(creator.getId(), pngFile(), "价格0", "分类", "描述",
                0L, 1, 0));
        assertThat(zeroPrice.getCode()).isEqualTo("VALIDATION_ERROR");

        verify(ipfsService, never()).addAndPin(any(byte[].class), anyString(), anyString());
        verify(chainService, never()).mint(anyString(), any(byte[].class), anyString());
        assertThat(seriesRepository.count()).isZero();
    }

    // ------------------------------------------------------------------
    // 集市与链上信息（通过 ChainService 实时查询）
    // ------------------------------------------------------------------

    @Test
    @DisplayName("集市列表与详情：只展示 APPROVED 系列；详情实时查询链上 totalSupply 与 getToken；链不可用返回 503")
    void marketDetailQueriesChainAndReportsUnavailable() {
        User creator = approvedCreator("creator7");
        Series series = mintApprovedSeries(creator, 10_000L, 2, 10);
        List<Token> tokens = tokensOf(series);
        long id1 = tokens.get(0).getTokenId();
        long id2 = tokens.get(1).getTokenId();

        doReturn(1002L).when(chainService).totalSupply();
        doReturn(chainToken(id1, creator.getChainAddress(), creator.getChainAddress(), series.getImageCid())).when(chainService).getToken(id1);
        doReturn(chainToken(id2, creator.getChainAddress(), creator.getChainAddress(), series.getImageCid())).when(chainService).getToken(id2);

        var page = marketService.listSeries(null, null, "newest", 0, 10);
        assertThat(page.totalElements()).isEqualTo(1);
        MarketDtos.SeriesSummary summary = page.content().get(0);
        assertThat(summary.name()).isEqualTo(series.getName());
        assertThat(summary.remainingCount()).isEqualTo(2);
        assertThat(summary.creator().username()).isEqualTo("creator7");

        MarketDtos.SeriesDetail detail = marketService.getSeriesDetail(series.getId());
        assertThat(detail.remainingCount()).isEqualTo(2);
        assertThat(detail.tokens()).hasSize(2);
        assertThat(detail.chain().contractAddress()).isEqualTo(CONTRACT_ADDRESS);
        assertThat(detail.chain().onChainTotalSupply()).isEqualTo(1002L);
        assertThat(detail.chain().tokens()).hasSize(2).allSatisfy(t -> {
            assertThat(t.exists()).isTrue();
            assertThat(t.metadataHash()).matches("^0x[0-9a-f]{64}$");
            assertThat(t.cid()).isEqualTo(series.getImageCid());
        });
        // 流转历史：2 条铸造记录
        assertThat(detail.transferHistory()).hasSize(2).allSatisfy(h -> assertThat(h.recordType()).isEqualTo(TransferType.MINT));

        // 关键词与分类过滤
        assertThat(marketService.listSeries("不存在的关键词", null, "newest", 0, 10).totalElements()).isZero();
        assertThat(marketService.listSeries(null, "不存在的分类", "newest", 0, 10).totalElements()).isZero();
        assertThat(marketService.listSeries(null, "数字艺术", "price_asc", 0, 10).totalElements()).isEqualTo(1);
        BusinessException badSort = expectBusiness(() -> marketService.listSeries(null, null, "hot", 0, 10));
        assertThat(badSort.getCode()).isEqualTo("VALIDATION_ERROR");

        // 单份藏品详情：以链上 ownerOf 为准
        doReturn(creator.getChainAddress()).when(chainService).ownerOf(id1);
        MarketDtos.TokenDetail tokenDetail = marketService.getTokenDetail(id1);
        assertThat(tokenDetail.tokenId()).isEqualTo(id1);
        assertThat(tokenDetail.chainOwner()).isEqualTo(creator.getChainAddress());
        assertThat(tokenDetail.status()).isEqualTo(TokenStatus.ON_SALE);
        assertThat(tokenDetail.transferHistory()).isNotEmpty();

        // 链上持有者与平台记录不一致 → 409
        doReturn("0x" + "ab".repeat(20)).when(chainService).ownerOf(id1);
        BusinessException mismatch = expectBusiness(() -> marketService.getTokenDetail(id1));
        assertThat(mismatch.getStatus()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(mismatch.getCode()).isEqualTo("CHAIN_OWNER_MISMATCH");

        // 链上不存在该 token（ownerOf revert）→ 404
        doThrow(new ChainRevertException(1, "token not exist")).when(chainService).ownerOf(id1);
        BusinessException notOnChain = expectBusiness(() -> marketService.getTokenDetail(id1));
        assertThat(notOnChain.getStatus()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(notOnChain.getCode()).isEqualTo("TOKEN_NOT_ON_CHAIN");

        // 链不可达：详情返回 503，不静默省略链上信息
        doThrow(new ChainUnavailableException("all nodes unreachable")).when(chainService).totalSupply();
        ChainUnavailableException unavailable = org.assertj.core.api.Assertions.catchThrowableOfType(
                () -> marketService.getSeriesDetail(series.getId()), ChainUnavailableException.class);
        assertThat(unavailable).isNotNull().hasMessageContaining("all nodes unreachable");
        // 单份藏品详情在链不可达时同样抛出 ChainUnavailableException（接口层映射为 503）
        doThrow(new ChainUnavailableException("all nodes unreachable")).when(chainService).ownerOf(id1);
        ChainUnavailableException tokenUnavailable = org.assertj.core.api.Assertions.catchThrowableOfType(
                () -> marketService.getTokenDetail(id1), ChainUnavailableException.class);
        assertThat(tokenUnavailable).isNotNull();
        verify(chainService, times(1)).getToken(eq(id1));
    }
}
