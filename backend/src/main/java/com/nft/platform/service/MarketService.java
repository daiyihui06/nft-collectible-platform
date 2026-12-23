package com.nft.platform.service;

import com.nft.platform.chain.ChainRevertException;
import com.nft.platform.chain.ChainService;
import com.nft.platform.chain.ChainToken;
import com.nft.platform.common.BusinessException;
import com.nft.platform.common.PageResponse;
import com.nft.platform.domain.ReviewStatus;
import com.nft.platform.domain.TokenStatus;
import com.nft.platform.dto.MarketDtos;
import com.nft.platform.entity.Series;
import com.nft.platform.entity.Token;
import com.nft.platform.entity.TransferRecord;
import com.nft.platform.entity.User;
import com.nft.platform.repository.SeriesRepository;
import com.nft.platform.repository.TokenRepository;
import com.nft.platform.repository.TransferRecordRepository;
import com.nft.platform.repository.UserRepository;
import jakarta.persistence.criteria.Predicate;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * 集市浏览服务：系列列表（关键词、分类、价格排序、分页）、系列详情（剩余份数、链上信息、流转历史）、
 * 单份藏品详情（以链上 ownerOf 为准校验）。
 */
@Service
public class MarketService {

    private final SeriesRepository seriesRepository;
    private final TokenRepository tokenRepository;
    private final UserRepository userRepository;
    private final TransferRecordRepository transferRecordRepository;
    private final ChainService chainService;
    private final ViewMapper viewMapper;

    public MarketService(SeriesRepository seriesRepository, TokenRepository tokenRepository,
                         UserRepository userRepository, TransferRecordRepository transferRecordRepository,
                         ChainService chainService, ViewMapper viewMapper) {
        this.seriesRepository = seriesRepository;
        this.tokenRepository = tokenRepository;
        this.userRepository = userRepository;
        this.transferRecordRepository = transferRecordRepository;
        this.chainService = chainService;
        this.viewMapper = viewMapper;
    }

    /** 集市列表：只展示审核通过（APPROVED）的系列 */
    @Transactional(readOnly = true)
    public PageResponse<MarketDtos.SeriesSummary> listSeries(String keyword, String category, String sort,
                                                             int page, int size) {
        int safePage = Math.max(page, 0);
        int safeSize = Math.min(Math.max(size, 1), 100);
        Sort sortSpec = resolveSort(sort);
        Pageable pageable = PageRequest.of(safePage, safeSize, sortSpec);

        final String kw = keyword == null ? "" : keyword.trim().toLowerCase(Locale.ROOT);
        final String cat = category == null ? "" : category.trim();
        Specification<Series> spec = (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            predicates.add(cb.equal(root.get("reviewStatus"), ReviewStatus.APPROVED));
            if (!kw.isEmpty()) {
                String like = "%" + kw + "%";
                predicates.add(cb.or(
                        cb.like(cb.lower(root.get("name")), like),
                        cb.like(cb.lower(root.get("description")), like)));
            }
            if (!cat.isEmpty()) {
                predicates.add(cb.equal(root.get("category"), cat));
            }
            return cb.and(predicates.toArray(new Predicate[0]));
        };

        Page<Series> seriesPage = seriesRepository.findAll(spec, pageable);
        Map<Long, User> creators = loadUsers(seriesPage.getContent().stream().map(Series::getCreatorId).toList());

        return PageResponse.of(seriesPage, series -> toSummary(series, creators.get(series.getCreatorId())));
    }

    private Sort resolveSort(String sort) {
        String key = sort == null ? "" : sort.trim().toLowerCase(Locale.ROOT);
        return switch (key) {
            case "", "newest" -> Sort.by(Sort.Direction.DESC, "createdAt").and(Sort.by(Sort.Direction.DESC, "id"));
            case "price_asc" -> Sort.by(Sort.Direction.ASC, "priceCents").and(Sort.by(Sort.Direction.DESC, "id"));
            case "price_desc" -> Sort.by(Sort.Direction.DESC, "priceCents").and(Sort.by(Sort.Direction.DESC, "id"));
            default -> throw BusinessException.badRequest("VALIDATION_ERROR", "sort 仅支持 newest / price_asc / price_desc");
        };
    }

    private MarketDtos.SeriesSummary toSummary(Series series, User creator) {
        long remaining = tokenRepository.countBySeriesIdAndStatus(series.getId(), TokenStatus.ON_SALE);
        return new MarketDtos.SeriesSummary(
                series.getId(), series.getName(), series.getCategory(), series.getDescription(),
                series.getImageCid(), series.getMetadataCid(), series.getMetadataHash(),
                series.getPriceCents(), series.getEditionCount(), series.getRoyaltyPercent(),
                series.getReviewStatus(), creator == null ? null : viewMapper.toCreatorBrief(creator),
                remaining, series.getCreatedAt());
    }

    /** 系列详情：链上信息通过 ChainService 实时查询，链不可用时返回 503，不静默省略 */
    @Transactional(readOnly = true)
    public MarketDtos.SeriesDetail getSeriesDetail(Long seriesId) {
        Series series = seriesRepository.findById(seriesId)
                .filter(s -> s.getReviewStatus() == ReviewStatus.APPROVED)
                .orElseThrow(() -> BusinessException.notFound("SERIES_NOT_FOUND", "系列不存在或未通过审核"));
        User creator = userRepository.findById(series.getCreatorId()).orElse(null);
        List<Token> tokens = tokenRepository.findBySeriesIdOrderByIdAsc(seriesId);
        Map<Long, User> owners = loadUsers(tokens.stream().map(Token::getOwnerId).toList());

        List<MarketDtos.TokenBrief> tokenViews = tokens.stream()
                .map(t -> viewMapper.toTokenBrief(t, owners.get(t.getOwnerId())))
                .toList();
        long remaining = tokens.stream().filter(t -> t.getStatus() == TokenStatus.ON_SALE).count();

        List<Long> onChainIds = tokens.stream().map(Token::getTokenId).filter(Objects::nonNull).toList();
        List<TransferRecord> records = onChainIds.isEmpty()
                ? List.of() : transferRecordRepository.findByTokenIdInOrderByIdDesc(onChainIds);
        List<MarketDtos.TransferRecordView> history = viewMapper.toTransferViews(records);

        // 链上信息：合约 totalSupply + 每份已上链 token 的 getToken 记录
        long onChainTotalSupply = chainService.totalSupply();
        List<MarketDtos.ChainTokenInfo> chainTokens = new ArrayList<>();
        for (Long onChainId : onChainIds) {
            ChainToken chainToken = chainService.getToken(onChainId);
            chainTokens.add(new MarketDtos.ChainTokenInfo(
                    chainToken.tokenId(), chainToken.creator(), chainToken.owner(),
                    "0x" + HexFormat.of().formatHex(chainToken.metadataHash()),
                    chainToken.cid(), chainToken.mintedAt(), chainToken.exists()));
        }
        MarketDtos.ChainSeriesInfo chainInfo = new MarketDtos.ChainSeriesInfo(
                chainService.getContractAddress(), chainService.getGroupId(), onChainTotalSupply, chainTokens);

        return new MarketDtos.SeriesDetail(
                series.getId(), series.getName(), series.getCategory(), series.getDescription(),
                series.getImageCid(), series.getMetadataCid(), series.getMetadataHash(),
                series.getPriceCents(), series.getEditionCount(), series.getRoyaltyPercent(),
                series.getReviewStatus(), creator == null ? null : viewMapper.toCreatorBrief(creator),
                remaining, tokenViews, chainInfo, history, series.getCreatedAt());
    }

    /**
     * 单份藏品详情（入参为链上 tokenId）。
     * 以链上 ownerOf 为准校验：ownerOf 调用失败（token 不存在）→ 404；链上持有者与平台记录不一致 → 409。
     */
    @Transactional(readOnly = true)
    public MarketDtos.TokenDetail getTokenDetail(Long tokenId) {
        Token token = tokenRepository.findByTokenId(tokenId)
                .filter(t -> ViewMapper.isPubliclyVisible(t.getStatus()))
                .orElseThrow(() -> BusinessException.notFound("TOKEN_NOT_FOUND", "藏品不存在或未上架"));

        // 以链上 ownerOf 为准校验
        String chainOwner;
        try {
            chainOwner = chainService.ownerOf(tokenId);
        } catch (ChainRevertException e) {
            throw BusinessException.notFound("TOKEN_NOT_ON_CHAIN", "链上不存在该 tokenId");
        }
        Series series = seriesRepository.findById(token.getSeriesId())
                .orElseThrow(() -> BusinessException.notFound("SERIES_NOT_FOUND", "藏品所属系列不存在"));
        User creator = userRepository.findById(series.getCreatorId()).orElse(null);
        User owner = userRepository.findById(token.getOwnerId()).orElse(null);
        if (owner == null || chainOwner == null || !chainOwner.equalsIgnoreCase(owner.getChainAddress())) {
            throw BusinessException.conflict("CHAIN_OWNER_MISMATCH", "链上持有者与平台记录不一致，请稍后重试或联系管理员");
        }
        List<TransferRecord> records = transferRecordRepository.findByTokenIdOrderByIdDesc(tokenId);

        return new MarketDtos.TokenDetail(
                token.getId(), tokenId, series.getId(), series.getName(), series.getCategory(), series.getDescription(),
                series.getImageCid(), series.getMetadataCid(), series.getMetadataHash(), series.getRoyaltyPercent(),
                series.getPriceCents(), token.getResalePriceCents(), token.getStatus(),
                creator == null ? null : viewMapper.toCreatorBrief(creator),
                viewMapper.toUserBrief(owner),
                chainOwner,
                token.getCreatedAt(), token.getUpdatedAt(),
                viewMapper.toTransferViews(records));
    }

    private Map<Long, User> loadUsers(List<Long> ids) {
        Map<Long, User> map = new HashMap<>();
        if (ids.isEmpty()) {
            return map;
        }
        userRepository.findAllById(ids).forEach(u -> map.put(u.getId(), u));
        return map;
    }
}
