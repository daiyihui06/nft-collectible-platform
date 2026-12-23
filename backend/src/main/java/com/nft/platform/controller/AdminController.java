package com.nft.platform.controller;

import com.nft.platform.common.PageResponse;
import com.nft.platform.dto.AdminDtos;
import com.nft.platform.dto.AuthDtos;
import com.nft.platform.dto.BlindBoxDtos;
import com.nft.platform.dto.CreatorDtos;
import com.nft.platform.dto.TokenDtos;
import com.nft.platform.security.AuthUser;
import com.nft.platform.service.AdminService;
import com.nft.platform.service.BlindBoxService;
import com.nft.platform.service.ReviewService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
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
 * 管理后台接口（/api/admin/** 在 SecurityConfig 中限制为 ADMIN 角色，非管理员 403）：
 * <ul>
 *   <li>GET/POST /api/admin/creator-applications：创作者申请列表 / 审核</li>
 *   <li>GET/POST /api/admin/kyc：实名申请列表 / 审核</li>
 *   <li>GET/POST /api/admin/series/review：待审核系列列表 / 审核（通过上架、驳回）</li>
 *   <li>GET /api/admin/users、POST /api/admin/users/{id}/disable：用户列表 / 禁用或解禁</li>
 *   <li>GET /api/admin/orders：订单列表（可按状态、类型筛选）</li>
 *   <li>GET /api/admin/stats：统计</li>
 *   <li>POST /api/admin/blind-boxes、POST /api/admin/blind-boxes/{id}/items、POST /api/admin/blind-boxes/{id}/activate</li>
 * </ul>
 */
@RestController
@RequestMapping("/api/admin")
public class AdminController {

    private final ReviewService reviewService;
    private final AdminService adminService;
    private final BlindBoxService blindBoxService;

    public AdminController(ReviewService reviewService, AdminService adminService, BlindBoxService blindBoxService) {
        this.reviewService = reviewService;
        this.adminService = adminService;
        this.blindBoxService = blindBoxService;
    }

    // ------------------------------------------------------------------
    // 创作者申请审核
    // ------------------------------------------------------------------

    /** 创作者申请列表；status 可选：PENDING / APPROVED / REJECTED */
    @GetMapping("/creator-applications")
    public List<CreatorDtos.ApplicationView> listCreatorApplications(@RequestParam(required = false) String status) {
        return reviewService.listCreatorApplications(status);
    }

    /** 审核创作者申请：通过后用户 creator_status=APPROVED，可铸造；驳回可重新申请 */
    @PostMapping("/creator-applications")
    public CreatorDtos.ApplicationView reviewCreatorApplication(
            @AuthenticationPrincipal AuthUser admin,
            @Valid @RequestBody AdminDtos.CreatorApplicationReviewRequest request) {
        return reviewService.reviewCreatorApplication(admin.id(), request);
    }

    // ------------------------------------------------------------------
    // 实名审核
    // ------------------------------------------------------------------

    /** 实名申请列表；status 可选：PENDING / APPROVED / REJECTED */
    @GetMapping("/kyc")
    public List<AuthDtos.UserView> listKyc(@RequestParam(required = false) String status) {
        return reviewService.listKyc(status);
    }

    /** 审核实名申请：通过后可购买、抽盲盒；结果写入站内通知 */
    @PostMapping("/kyc")
    public AuthDtos.UserView reviewKyc(@AuthenticationPrincipal AuthUser admin,
                                       @Valid @RequestBody AdminDtos.KycReviewRequest request) {
        return reviewService.reviewKyc(admin.id(), request);
    }

    // ------------------------------------------------------------------
    // 系列审核
    // ------------------------------------------------------------------

    /** 待审核系列列表；status 可选：PENDING / APPROVED / REJECTED / FAILED / MINTING */
    @GetMapping("/series/review")
    public List<CreatorDtos.CreatorSeriesView> listSeriesForReview(@RequestParam(required = false) String status) {
        return reviewService.listSeriesForReview(status);
    }

    /**
     * 审核系列：通过 → series=APPROVED，tokens PENDING_REVIEW→ON_SALE；
     * 驳回 → series=REJECTED，tokens→REJECTED（不可购买、转赠、挂牌）。结果通知创作者。
     */
    @PostMapping("/series/review")
    public CreatorDtos.CreatorSeriesView reviewSeries(@AuthenticationPrincipal AuthUser admin,
                                                      @Valid @RequestBody AdminDtos.SeriesReviewRequest request) {
        return reviewService.reviewSeries(admin.id(), request);
    }

    // ------------------------------------------------------------------
    // 用户与订单
    // ------------------------------------------------------------------

    /** 用户列表：keyword 匹配用户名或昵称，分页 */
    @GetMapping("/users")
    public PageResponse<AuthDtos.UserView> listUsers(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false, defaultValue = "0") int page,
            @RequestParam(required = false, defaultValue = "20") int size) {
        return adminService.listUsers(keyword, page, size);
    }

    /** 禁用 / 解禁用户（不可禁用管理员或自己）；被禁用用户已签发的 JWT 立即失效 */
    @PostMapping("/users/{id}/disable")
    public AuthDtos.UserView disableUser(@AuthenticationPrincipal AuthUser admin,
                                         @PathVariable Long id,
                                         @RequestBody(required = false) AdminDtos.DisableUserRequest request) {
        boolean disabled = request == null || request.disabled() == null || request.disabled();
        return adminService.setDisabled(admin.id(), id, disabled);
    }

    /** 订单列表：status（PROCESSING/COMPLETED/FAILED）、type（PRIMARY/RESALE/BLIND_BOX）可选，分页 */
    @GetMapping("/orders")
    public PageResponse<TokenDtos.OrderView> listOrders(
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String type,
            @RequestParam(required = false, defaultValue = "0") int page,
            @RequestParam(required = false, defaultValue = "20") int size) {
        return adminService.listOrders(status, type, page, size);
    }

    /** 平台统计（实时数据库聚合） */
    @GetMapping("/stats")
    public AdminDtos.StatsView stats() {
        return adminService.stats();
    }

    // ------------------------------------------------------------------
    // 盲盒管理
    // ------------------------------------------------------------------

    /** 创建盲盒活动（初始 DRAFT，不对外可见） */
    @PostMapping("/blind-boxes")
    public ResponseEntity<BlindBoxDtos.BoxView> createBox(@Valid @RequestBody BlindBoxDtos.CreateBoxRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(blindBoxService.createBox(request));
    }

    /**
     * 批量入池：逐件用创作者私钥链上转给 platform 托管，成功才写 blind_box_items 并改 IN_BLIND_BOX；
     * 任一失败整库事务回滚，活动保持 DRAFT，错误信息列出已上链的 tokenId 与交易哈希。
     */
    @PostMapping("/blind-boxes/{id}/items")
    public BlindBoxDtos.BoxDetailView addItems(@PathVariable Long id,
                                               @Valid @RequestBody BlindBoxDtos.AddItemsRequest request) {
        return blindBoxService.addItems(id, request);
    }

    /** 激活活动（DRAFT 且奖池非空 → ACTIVE），激活后才对用户可见可抽 */
    @PostMapping("/blind-boxes/{id}/activate")
    public BlindBoxDtos.BoxDetailView activate(@PathVariable Long id) {
        return blindBoxService.activate(id);
    }
}
