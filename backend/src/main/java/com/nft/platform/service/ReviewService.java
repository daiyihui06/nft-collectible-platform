package com.nft.platform.service;

import com.nft.platform.common.BusinessException;
import com.nft.platform.domain.ApplicationStatus;
import com.nft.platform.domain.CreatorStatus;
import com.nft.platform.domain.KycStatus;
import com.nft.platform.domain.ReviewStatus;
import com.nft.platform.domain.TokenStatus;
import com.nft.platform.dto.AdminDtos;
import com.nft.platform.dto.AuthDtos;
import com.nft.platform.dto.CreatorDtos;
import com.nft.platform.entity.CreatorApplication;
import com.nft.platform.entity.Series;
import com.nft.platform.entity.Token;
import com.nft.platform.entity.User;
import com.nft.platform.repository.CreatorApplicationRepository;
import com.nft.platform.repository.SeriesRepository;
import com.nft.platform.repository.TokenRepository;
import com.nft.platform.repository.UserRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 管理员审核服务：系列审核、创作者申请审核、实名申请审核。
 *
 * <p>系列审核通过：series=APPROVED，tokens 由 PENDING_REVIEW 改为 ON_SALE（可购买、可入盲盒）；
 * 驳回：series=REJECTED，tokens 改为 REJECTED（不可购买、不可转赠、不可挂牌）。审核结果均通知申请人。</p>
 */
@Service
public class ReviewService {

    private final SeriesRepository seriesRepository;
    private final TokenRepository tokenRepository;
    private final CreatorApplicationRepository creatorApplicationRepository;
    private final UserRepository userRepository;
    private final NotificationService notificationService;
    private final MintService mintService;

    public ReviewService(SeriesRepository seriesRepository, TokenRepository tokenRepository,
                         CreatorApplicationRepository creatorApplicationRepository, UserRepository userRepository,
                         NotificationService notificationService, MintService mintService) {
        this.seriesRepository = seriesRepository;
        this.tokenRepository = tokenRepository;
        this.creatorApplicationRepository = creatorApplicationRepository;
        this.userRepository = userRepository;
        this.notificationService = notificationService;
        this.mintService = mintService;
    }

    // ------------------------------------------------------------------
    // 系列审核
    // ------------------------------------------------------------------

    @Transactional(readOnly = true)
    public List<CreatorDtos.CreatorSeriesView> listSeriesForReview(String status) {
        ReviewStatus reviewStatus = parseReviewStatus(status);
        List<Series> seriesList = seriesRepository.findByReviewStatus(reviewStatus,
                org.springframework.data.domain.PageRequest.of(0, 200, org.springframework.data.domain.Sort.by("id").descending())).getContent();
        List<CreatorDtos.CreatorSeriesView> views = new ArrayList<>(seriesList.size());
        for (Series series : seriesList) {
            views.add(mintService.getCreatorSeriesView(series.getId()));
        }
        return views;
    }

    private ReviewStatus parseReviewStatus(String status) {
        if (status == null || status.isBlank()) {
            return ReviewStatus.PENDING;
        }
        try {
            return ReviewStatus.valueOf(status.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            throw BusinessException.badRequest("VALIDATION_ERROR", "status 取值非法: " + status);
        }
    }

    /** 审核系列：通过则全部 PENDING_REVIEW 的份改为 ON_SALE，驳回则改为 REJECTED */
    @Transactional
    public CreatorDtos.CreatorSeriesView reviewSeries(Long adminId, AdminDtos.SeriesReviewRequest request) {
        Series series = seriesRepository.findById(request.seriesId())
                .orElseThrow(() -> BusinessException.notFound("SERIES_NOT_FOUND", "系列不存在"));
        if (series.getReviewStatus() != ReviewStatus.PENDING) {
            throw BusinessException.conflict("SERIES_NOT_PENDING", "该系列当前状态为 " + series.getReviewStatus() + "，不可审核");
        }
        boolean approved = Boolean.TRUE.equals(request.approved());
        String reason = request.reason() == null ? "" : request.reason().trim();
        List<Token> tokens = tokenRepository.findBySeriesIdOrderByIdAsc(series.getId());
        List<Token> pendingTokens = tokens.stream().filter(t -> t.getStatus() == TokenStatus.PENDING_REVIEW).toList();
        if (pendingTokens.size() != tokens.size() || pendingTokens.isEmpty()) {
            throw BusinessException.conflict("SERIES_TOKEN_STATE_INVALID", "系列下的藏品不处于待审核状态，无法审核");
        }
        TokenStatus target = approved ? TokenStatus.ON_SALE : TokenStatus.REJECTED;
        for (Token token : pendingTokens) {
            LocalDateTime now = LocalDateTime.now();
            int updated = tokenRepository.compareAndSetStatus(token.getId(), TokenStatus.PENDING_REVIEW,
                    token.getVersion(), target, now);
            if (updated == 0) {
                throw BusinessException.conflict("SERIES_TOKEN_STATE_INVALID", "藏品状态已被并发修改，请重试");
            }
        }
        series.setReviewStatus(approved ? ReviewStatus.APPROVED : ReviewStatus.REJECTED);
        seriesRepository.save(series);

        String content = approved
                ? "您的系列《" + series.getName() + "》已通过审核，共 " + tokens.size() + " 份藏品已上架可售。"
                : "您的系列《" + series.getName() + "》未通过审核，已驳回。" + (reason.isEmpty() ? "" : "原因：" + reason);
        notificationService.notify(series.getCreatorId(), approved ? "系列审核通过" : "系列审核驳回", content);
        return mintService.getCreatorSeriesView(series.getId());
    }

    // ------------------------------------------------------------------
    // 创作者申请审核
    // ------------------------------------------------------------------

    @Transactional(readOnly = true)
    public List<CreatorDtos.ApplicationView> listCreatorApplications(String status) {
        List<CreatorApplication> applications;
        if (status == null || status.isBlank()) {
            applications = creatorApplicationRepository.findByStatusOrderByIdDesc(ApplicationStatus.PENDING);
        } else {
            ApplicationStatus parsed = parseApplicationStatus(status);
            applications = (parsed == null)
                    ? creatorApplicationRepository.findAllByOrderByIdDesc()
                    : creatorApplicationRepository.findByStatusOrderByIdDesc(parsed);
        }
        List<CreatorDtos.ApplicationView> views = new ArrayList<>(applications.size());
        for (CreatorApplication application : applications) {
            User user = userRepository.findById(application.getUserId()).orElse(null);
            views.add(new CreatorDtos.ApplicationView(
                    application.getId(), application.getUserId(),
                    user == null ? null : user.getUsername(), user == null ? null : user.getNickname(),
                    application.getReason(), application.getStatus(),
                    application.getCreatedAt(), application.getReviewedAt()));
        }
        return views;
    }

    private ApplicationStatus parseApplicationStatus(String status) {
        String normalized = status.trim().toUpperCase();
        if ("ALL".equals(normalized)) {
            return null;
        }
        try {
            return ApplicationStatus.valueOf(normalized);
        } catch (IllegalArgumentException e) {
            throw BusinessException.badRequest("VALIDATION_ERROR", "status 取值非法: " + status);
        }
    }

    @Transactional
    public CreatorDtos.ApplicationView reviewCreatorApplication(Long adminId, AdminDtos.CreatorApplicationReviewRequest request) {
        CreatorApplication application = creatorApplicationRepository.findById(request.applicationId())
                .orElseThrow(() -> BusinessException.notFound("APPLICATION_NOT_FOUND", "申请记录不存在"));
        if (application.getStatus() != ApplicationStatus.PENDING) {
            throw BusinessException.conflict("APPLICATION_NOT_PENDING", "该申请已审核，不可重复操作");
        }
        boolean approved = Boolean.TRUE.equals(request.approved());
        String reason = request.reason() == null ? "" : request.reason().trim();
        User applicant = userRepository.findById(application.getUserId())
                .orElseThrow(() -> BusinessException.notFound("USER_NOT_FOUND", "申请人不存在"));
        if (applicant.getCreatorStatus() != CreatorStatus.PENDING) {
            throw BusinessException.conflict("APPLICANT_STATE_INVALID", "申请人当前创作者状态异常，无法审核");
        }
        application.setStatus(approved ? ApplicationStatus.APPROVED : ApplicationStatus.REJECTED);
        application.setReviewedAt(LocalDateTime.now());
        creatorApplicationRepository.save(application);
        applicant.setCreatorStatus(approved ? CreatorStatus.APPROVED : CreatorStatus.REJECTED);
        userRepository.save(applicant);

        String content = approved
                ? "恭喜，您的创作者申请已通过审核，现在可以提交藏品铸造。"
                : "很抱歉，您的创作者申请未通过审核。" + (reason.isEmpty() ? "" : "原因：" + reason);
        notificationService.notify(applicant.getId(), approved ? "创作者申请通过" : "创作者申请驳回", content);
        return new CreatorDtos.ApplicationView(application.getId(), application.getUserId(), applicant.getUsername(),
                applicant.getNickname(), application.getReason(), application.getStatus(),
                application.getCreatedAt(), application.getReviewedAt());
    }

    // ------------------------------------------------------------------
    // 实名认证审核
    // ------------------------------------------------------------------

    @Transactional(readOnly = true)
    public List<AuthDtos.UserView> listKyc(String status) {
        KycStatus kycStatus = parseKycStatus(status);
        return userRepository.findByKycStatusOrderByIdDesc(kycStatus).stream().map(AuthDtos.UserView::from).toList();
    }

    private KycStatus parseKycStatus(String status) {
        if (status == null || status.isBlank()) {
            return KycStatus.PENDING;
        }
        try {
            return KycStatus.valueOf(status.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            throw BusinessException.badRequest("VALIDATION_ERROR", "status 取值非法: " + status);
        }
    }

    @Transactional
    public AuthDtos.UserView reviewKyc(Long adminId, AdminDtos.KycReviewRequest request) {
        User user = userRepository.findById(request.userId())
                .orElseThrow(() -> BusinessException.notFound("USER_NOT_FOUND", "用户不存在"));
        if (user.getKycStatus() != KycStatus.PENDING) {
            throw BusinessException.conflict("KYC_NOT_PENDING", "该用户没有待审核的实名申请");
        }
        boolean approved = Boolean.TRUE.equals(request.approved());
        String reason = request.reason() == null ? "" : request.reason().trim();
        user.setKycStatus(approved ? KycStatus.APPROVED : KycStatus.REJECTED);
        userRepository.save(user);
        String content = approved
                ? "您的实名认证已通过审核，现在可以购买藏品与抽取盲盒。"
                : "您的实名认证未通过审核。" + (reason.isEmpty() ? "" : "原因：" + reason);
        notificationService.notify(user.getId(), approved ? "实名认证通过" : "实名认证驳回", content);
        return AuthDtos.UserView.from(user);
    }
}
