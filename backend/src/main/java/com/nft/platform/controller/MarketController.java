package com.nft.platform.controller;

import com.nft.platform.common.PageResponse;
import com.nft.platform.dto.MarketDtos;
import com.nft.platform.service.MarketService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 集市浏览接口（全部公开，无需登录）：
 * <ul>
 *   <li>GET /api/market/series?keyword=&amp;category=&amp;sort=newest|price_asc|price_desc&amp;page=&amp;size=</li>
 *   <li>GET /api/market/series/{id}：含剩余份数、链上信息（实时查询合约）、流转历史</li>
 *   <li>GET /api/market/tokens/{tokenId}：以链上 ownerOf 为准校验后返回详情</li>
 * </ul>
 * 链不可达时系列详情 / 藏品详情返回 503 CHAIN_UNAVAILABLE，不静默降级。
 */
@RestController
@RequestMapping("/api/market")
public class MarketController {

    private final MarketService marketService;

    public MarketController(MarketService marketService) {
        this.marketService = marketService;
    }

    /** 集市列表：仅展示审核通过（APPROVED）的系列，支持关键词、分类、价格排序、分页 */
    @GetMapping("/series")
    public PageResponse<MarketDtos.SeriesSummary> listSeries(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String category,
            @RequestParam(required = false, defaultValue = "newest") String sort,
            @RequestParam(required = false, defaultValue = "0") int page,
            @RequestParam(required = false, defaultValue = "12") int size) {
        return marketService.listSeries(keyword, category, sort, page, size);
    }

    /** 系列详情 */
    @GetMapping("/series/{id}")
    public MarketDtos.SeriesDetail getSeries(@PathVariable Long id) {
        return marketService.getSeriesDetail(id);
    }

    /** 单份藏品详情（tokenId 为链上 tokenId） */
    @GetMapping("/tokens/{tokenId}")
    public MarketDtos.TokenDetail getToken(@PathVariable Long tokenId) {
        return marketService.getTokenDetail(tokenId);
    }
}
