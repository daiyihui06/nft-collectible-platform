package com.nft.platform.service;

import com.nft.platform.common.BusinessException;
import com.nft.platform.domain.ApplicationStatus;
import com.nft.platform.domain.CreatorStatus;
import com.nft.platform.domain.OrderStatus;
import com.nft.platform.domain.OrderType;
import com.nft.platform.dto.CreatorDtos;
import com.nft.platform.entity.CreatorApplication;
import com.nft.platform.entity.OrderRecord;
import com.nft.platform.entity.Series;
import com.nft.platform.entity.Token;
import com.nft.platform.entity.User;
import com.nft.platform.repository.CreatorApplicationRepository;
import com.nft.platform.repository.OrderRepository;
import com.nft.platform.repository.SeriesRepository;
import com.nft.platform.repository.TokenRepository;
import com.nft.platform.repository.UserRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;

/** 创作者中心：申请成为创作者、查看自己的系列、查看销售收益。 */
@Service
public class CreatorService {

    private final UserService userService;
    private final UserRepository userRepository;
    private final CreatorApplicationRepository creatorApplicationRepository;
    private final NotificationService notificationService;
    private final MintService mintService;
    private final OrderRepository orderRepository;
    private final TokenRepository tokenRepository;
    private final SeriesRepository seriesRepository;

    public CreatorService(UserService userService, UserRepository userRepository,
                          CreatorApplicationRepository creatorApplicationRepository,
                          NotificationService notificationService, MintService mintService,
                          OrderRepository orderRepository, TokenRepository tokenRepository,
                          SeriesRepository seriesRepository) {
        this.userService = userService;
        this.userRepository = userRepository;
        this.creatorApplicationRepository = creatorApplicationRepository;
        this.notificationService = notificationService;
        this.mintService = mintService;
        this.orderRepository = orderRepository;
        this.tokenRepository = tokenRepository;
        this.seriesRepository = seriesRepository;
    }

    /** 提交创作者申请：仅 NONE / REJECTED 可申请；条件更新 creator_status 防止并发重复提交。 */
    @Transactional
    public CreatorDtos.ApplicationView apply(Long userId, String reason) {
        userService.requireActive(userId);
        String cleanReason = reason == null ? "" : reason.trim();
        if (cleanReason.isEmpty() || cleanReason.length() > 500) {
            throw BusinessException.badRequest("VALIDATION_ERROR", "申请理由不能为空且最长 500 个字符");
        }
        int updated = userRepository.compareAndSetCreatorStatus(userId,
                List.of(CreatorStatus.NONE, CreatorStatus.REJECTED), CreatorStatus.PENDING);
        if (updated == 0) {
            User current = userService.getRequired(userId);
            if (current.getCreatorStatus() == CreatorStatus.APPROVED) {
                throw BusinessException.conflict("ALREADY_CREATOR", "您已是审核通过的创作者");
            }
            throw BusinessException.conflict("CREATOR_APPLICATION_PENDING", "创作者申请审核中，请勿重复提交");
        }
        CreatorApplication application = new CreatorApplication();
        application.setUserId(userId);
        application.setReason(cleanReason);
        application.setStatus(ApplicationStatus.PENDING);
        application = creatorApplicationRepository.save(application);

        notificationService.notify(userId, "创作者申请已提交", "您的创作者申请已提交，请等待管理员审核。");
        User user = userService.getRequired(userId);
        return new CreatorDtos.ApplicationView(application.getId(), userId, user.getUsername(), user.getNickname(),
                application.getReason(), application.getStatus(), application.getCreatedAt(), application.getReviewedAt());
    }

    public List<CreatorDtos.CreatorSeriesView> mySeries(Long userId) {
        userService.requireActive(userId);
        return mintService.listMySeries(userId);
    }

    /**
     * 我的销售收益：统计自己系列下所有已完成订单中实际归创作者的金额。
     * 首购/盲盒：创作者所得 = sellerIncomeCents；转售：创作者所得 = 版税（卖家就是创作者时再并入卖家所得）。
     */
    @Transactional(readOnly = true)
    public CreatorDtos.CreatorSalesResponse mySales(Long userId) {
        userService.requireActive(userId);
        List<OrderRecord> orders = orderRepository.findCompletedOrdersByCreator(userId, OrderStatus.COMPLETED);
        long totalIncome = 0L;
        List<CreatorDtos.CreatorSaleView> views = new ArrayList<>(orders.size());
        for (OrderRecord order : orders) {
            Token token = tokenRepository.findByTokenId(order.getTokenId()).orElse(null);
            Series series = token == null ? null : seriesRepository.findById(token.getSeriesId()).orElse(null);
            User buyer = userRepository.findById(order.getBuyerId()).orElse(null);
            long creatorIncome;
            if (order.getOrderType() == OrderType.RESALE) {
                creatorIncome = order.getRoyaltyCents();
                if (order.getSellerId().equals(userId)) {
                    creatorIncome += order.getSellerIncomeCents();
                }
            } else {
                // PRIMARY / BLIND_BOX：sellerIncomeCents 即创作者所得
                creatorIncome = order.getSellerIncomeCents();
            }
            totalIncome += creatorIncome;
            views.add(new CreatorDtos.CreatorSaleView(
                    order.getId(), order.getOrderType(), order.getTokenId(),
                    series == null ? null : series.getName(),
                    order.getBuyerId(), buyer == null ? null : buyer.getUsername(),
                    order.getAmountCents(), order.getFeeCents(), order.getRoyaltyCents(),
                    order.getSellerIncomeCents(), creatorIncome, order.getStatus(), order.getCreatedAt()));
        }
        return new CreatorDtos.CreatorSalesResponse(totalIncome, views);
    }
}
