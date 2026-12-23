package com.nft.platform.controller;

import com.nft.platform.dto.BlindBoxDtos;
import com.nft.platform.security.AuthUser;
import com.nft.platform.service.BlindBoxService;
import jakarta.validation.Valid;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 盲盒接口：
 * <ul>
 *   <li>GET /api/blind-boxes：活动列表（公开）</li>
 *   <li>GET /api/blind-boxes/{id}：奖池构成与剩余公开（公开；DRAFT 不可见）</li>
 *   <li>POST /api/blind-boxes/{id}/draw：抽取（需登录且实名通过；idempotencyKey 可选）</li>
 * </ul>
 */
@RestController
@RequestMapping("/api/blind-boxes")
public class BlindBoxController {

    private final BlindBoxService blindBoxService;

    public BlindBoxController(BlindBoxService blindBoxService) {
        this.blindBoxService = blindBoxService;
    }

    @GetMapping
    public List<BlindBoxDtos.BoxView> listBoxes() {
        return blindBoxService.listBoxes();
    }

    @GetMapping("/{id}")
    public BlindBoxDtos.BoxDetailView getBox(@PathVariable Long id) {
        return blindBoxService.getBoxDetail(id);
    }

    /**
     * 抽取：校验实名 → 事务内从 AVAILABLE 随机选一件加悲观锁并抢占为 DRAWN、扣款冻结、建 PROCESSING 订单 →
     * platform 私钥链上转给买家 → 成功定稿分账（创作者 95%、平台 5%）、活动抽空自动 ENDED；
     * 失败退款并恢复奖品为 AVAILABLE；结果未知时先查链，不盲目重发。
     * 请求体可省略；重复使用同一 idempotencyKey 返回 409。
     */
    @PostMapping("/{id}/draw")
    public BlindBoxDtos.DrawResponse draw(@AuthenticationPrincipal AuthUser user,
                                          @PathVariable Long id,
                                          @RequestBody(required = false) @Valid BlindBoxDtos.DrawRequest request) {
        String idempotencyKey = request == null ? null : request.idempotencyKey();
        return blindBoxService.draw(user.id(), id, idempotencyKey);
    }
}
