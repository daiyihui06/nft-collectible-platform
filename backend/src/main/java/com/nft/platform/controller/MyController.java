package com.nft.platform.controller;

import com.nft.platform.common.PageResponse;
import com.nft.platform.dto.TokenDtos;
import com.nft.platform.security.AuthUser;
import com.nft.platform.service.PurchaseService;
import com.nft.platform.service.TokenService;
import jakarta.validation.Valid;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * “我的”相关接口：
 * <ul>
 *   <li>GET /api/my/tokens：我持有的藏品（OWNED / LISTED）</li>
 *   <li>GET /api/my/orders：我作为买家或卖家的订单</li>
 *   <li>POST /api/my/tokens/{id}/gift：转赠（仅 OWNED；链上失败不改库）</li>
 *   <li>POST /api/my/tokens/{id}/list：挂牌（仅 OWNED）</li>
 *   <li>POST /api/my/tokens/{id}/unlist：下架（仅 LISTED）</li>
 *   <li>POST /api/orders/purchase：购买（一口价首购与转售共用，需实名通过）</li>
 * </ul>
 * 路径中的 {id} 为 tokens 表主键 id（不是链上 tokenId）。
 */
@RestController
@RequestMapping("/api")
public class MyController {

    private final TokenService tokenService;
    private final PurchaseService purchaseService;

    public MyController(TokenService tokenService, PurchaseService purchaseService) {
        this.tokenService = tokenService;
        this.purchaseService = purchaseService;
    }

    @GetMapping("/my/tokens")
    public List<TokenDtos.MyTokenView> myTokens(@AuthenticationPrincipal AuthUser user) {
        return tokenService.myTokens(user.id());
    }

    @GetMapping("/my/orders")
    public PageResponse<TokenDtos.OrderView> myOrders(
            @AuthenticationPrincipal AuthUser user,
            @RequestParam(required = false, defaultValue = "0") int page,
            @RequestParam(required = false, defaultValue = "20") int size) {
        return purchaseService.myOrders(user.id(), page, size);
    }

    /** 转赠：仅 OWNED 可转；LISTED、IN_BLIND_BOX 等状态一律拒绝；链上成功才改 owner 并写 GIFT 记录 */
    @PostMapping("/my/tokens/{id}/gift")
    public TokenDtos.GiftResponse gift(@AuthenticationPrincipal AuthUser user,
                                       @PathVariable Long id,
                                       @Valid @RequestBody TokenDtos.GiftRequest request) {
        return tokenService.gift(user.id(), id, request.toUsername());
    }

    /** 挂牌转售：仅 OWNED 可挂，设置挂牌价后状态变 LISTED */
    @PostMapping("/my/tokens/{id}/list")
    public TokenDtos.MyTokenView list(@AuthenticationPrincipal AuthUser user,
                                      @PathVariable Long id,
                                      @Valid @RequestBody TokenDtos.ListRequest request) {
        return tokenService.listForSale(user.id(), id, request.priceCents());
    }

    /** 下架：仅 LISTED 可下架，恢复 OWNED */
    @PostMapping("/my/tokens/{id}/unlist")
    public TokenDtos.MyTokenView unlist(@AuthenticationPrincipal AuthUser user, @PathVariable Long id) {
        return tokenService.unlist(user.id(), id);
    }

    /**
     * 购买（一口价首购 / 转售）：需实名通过。
     * 流程：校验 → 事务内锁定 token、扣款、建 PROCESSING 订单 → 链上 transfer → 成功定稿分账入账；
     * 链上失败退款解锁并返回明确错误，链不可达返回 503。
     */
    @PostMapping("/orders/purchase")
    public TokenDtos.PurchaseResult purchase(@AuthenticationPrincipal AuthUser user,
                                             @Valid @RequestBody TokenDtos.PurchaseRequest request) {
        return purchaseService.purchase(user.id(), request);
    }
}
