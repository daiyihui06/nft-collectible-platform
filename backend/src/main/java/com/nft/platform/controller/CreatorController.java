package com.nft.platform.controller;

import com.nft.platform.dto.CreatorDtos;
import com.nft.platform.security.AuthUser;
import com.nft.platform.service.CreatorService;
import com.nft.platform.service.MintService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;

/**
 * 创作者中心接口：
 * <ul>
 *   <li>POST /api/creator/apply：申请成为创作者（进入 PENDING，等待管理员审核）</li>
 *   <li>POST /api/creator/mint（multipart）：铸造新系列，仅 creator_status=APPROVED 可调用</li>
 *   <li>GET /api/creator/series：我的系列（含每份藏品的链上编号与状态）</li>
 *   <li>GET /api/creator/sales：我的销售与版税收入明细</li>
 * </ul>
 */
@RestController
@RequestMapping("/api/creator")
public class CreatorController {

    private final CreatorService creatorService;
    private final MintService mintService;

    public CreatorController(CreatorService creatorService, MintService mintService) {
        this.creatorService = creatorService;
        this.mintService = mintService;
    }

    @PostMapping("/apply")
    public ResponseEntity<CreatorDtos.ApplicationView> apply(@AuthenticationPrincipal AuthUser user,
                                                             @Valid @RequestBody CreatorDtos.CreatorApplyRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(creatorService.apply(user.id(), request.reason()));
    }

    /**
     * 铸造（multipart/form-data）：
     * 字段：image（图片文件，jpg/png/gif/webp）、name、category、description、priceCents（分，long）、
     * editionCount（1–10）、royaltyPercent（0–20）。
     * 流程：校验资格与图片 → 图片进 IPFS 并 pin → 元数据 JSON 进 IPFS 并 pin → 算 SHA-256 →
     * series/tokens 落库 MINTING → 逐份用创作者私钥调合约 mint → 全部成功后改 PENDING 提交审核；
     * 任一份失败返回 502/503 且系列标记 FAILED（已铸份保留记录但不可售），绝不留假成功。
     */
    @PostMapping(value = "/mint", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<CreatorDtos.CreatorSeriesView> mint(
            @AuthenticationPrincipal AuthUser user,
            @RequestPart("image") MultipartFile image,
            @RequestParam("name") String name,
            @RequestParam("category") String category,
            @RequestParam("description") String description,
            @RequestParam("priceCents") long priceCents,
            @RequestParam("editionCount") int editionCount,
            @RequestParam("royaltyPercent") int royaltyPercent) {
        CreatorDtos.CreatorSeriesView view = mintService.mint(
                user.id(), image, name, category, description, priceCents, editionCount, royaltyPercent);
        return ResponseEntity.status(HttpStatus.CREATED).body(view);
    }

    @GetMapping("/series")
    public List<CreatorDtos.CreatorSeriesView> mySeries(@AuthenticationPrincipal AuthUser user) {
        return mintService.listMySeries(user.id());
    }

    @GetMapping("/sales")
    public CreatorDtos.CreatorSalesResponse mySales(@AuthenticationPrincipal AuthUser user) {
        return creatorService.mySales(user.id());
    }
}
