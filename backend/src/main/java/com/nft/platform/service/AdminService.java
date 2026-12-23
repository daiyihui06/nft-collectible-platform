package com.nft.platform.service;

import com.nft.platform.common.BusinessException;
import com.nft.platform.common.PageResponse;
import com.nft.platform.domain.ApplicationStatus;
import com.nft.platform.domain.BoxStatus;
import com.nft.platform.domain.CreatorStatus;
import com.nft.platform.domain.KycStatus;
import com.nft.platform.domain.OrderStatus;
import com.nft.platform.domain.OrderType;
import com.nft.platform.domain.ReviewStatus;
import com.nft.platform.domain.Role;
import com.nft.platform.domain.TokenStatus;
import com.nft.platform.dto.AdminDtos;
import com.nft.platform.dto.AuthDtos;
import com.nft.platform.dto.TokenDtos;
import com.nft.platform.entity.OrderRecord;
import com.nft.platform.entity.Series;
import com.nft.platform.entity.Token;
import com.nft.platform.entity.User;
import com.nft.platform.repository.BlindBoxRepository;
import com.nft.platform.repository.CreatorApplicationRepository;
import com.nft.platform.repository.OrderRepository;
import com.nft.platform.repository.SeriesRepository;
import com.nft.platform.repository.TokenRepository;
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
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** 管理后台：用户列表 / 禁用、订单列表、平台统计。 */
@Service
public class AdminService {

    private final UserRepository userRepository;
    private final OrderRepository orderRepository;
    private final TokenRepository tokenRepository;
    private final SeriesRepository seriesRepository;
    private final CreatorApplicationRepository creatorApplicationRepository;
    private final BlindBoxRepository blindBoxRepository;
    private final UserService userService;
    private final ViewMapper viewMapper;

    public AdminService(UserRepository userRepository, OrderRepository orderRepository, TokenRepository tokenRepository,
                        SeriesRepository seriesRepository, CreatorApplicationRepository creatorApplicationRepository,
                        BlindBoxRepository blindBoxRepository, UserService userService, ViewMapper viewMapper) {
        this.userRepository = userRepository;
        this.orderRepository = orderRepository;
        this.tokenRepository = tokenRepository;
        this.seriesRepository = seriesRepository;
        this.creatorApplicationRepository = creatorApplicationRepository;
        this.blindBoxRepository = blindBoxRepository;
        this.userService = userService;
        this.viewMapper = viewMapper;
    }

    /** 用户列表：支持按用户名 / 昵称关键词模糊查询，分页 */
    @Transactional(readOnly = true)
    public PageResponse<AuthDtos.UserView> listUsers(String keyword, int page, int size) {
        Pageable pageable = PageRequest.of(Math.max(page, 0), clampSize(size), Sort.by(Sort.Direction.DESC, "id"));
        final String kw = keyword == null ? "" : keyword.trim().toLowerCase(Locale.ROOT);
        Specification<User> spec = (root, query, cb) -> {
            if (kw.isEmpty()) {
                return cb.conjunction();
            }
            String like = "%" + kw + "%";
            return cb.or(cb.like(cb.lower(root.get("username")), like), cb.like(cb.lower(root.get("nickname")), like));
        };
        Page<User> users = userRepository.findAll(spec, pageable);
        return PageResponse.of(users, AuthDtos.UserView::from);
    }

    /** 禁用 / 解禁用户。管理员账号与 platform 平台托管账号不允许被禁用（同级保护）；禁用后该用户无法登录，已签发令牌立即失效。 */
    @Transactional
    public AuthDtos.UserView setDisabled(Long adminId, Long userId, Boolean disabled) {
        User target = userService.getRequired(userId);
        if (target.getRole() == Role.ADMIN) {
            throw BusinessException.conflict("CANNOT_DISABLE_ADMIN", "不能禁用管理员账号");
        }
        if (target.getUsername().equals(userService.platformUsername())) {
            throw BusinessException.conflict("CANNOT_DISABLE_PLATFORM", "不能禁用平台托管账号");
        }
        if (target.getId().equals(adminId)) {
            throw BusinessException.conflict("CANNOT_DISABLE_SELF", "不能禁用当前登录账号");
        }
        boolean flag = disabled == null || disabled;
        target.setDisabled(flag);
        userRepository.save(target);
        return AuthDtos.UserView.from(target);
    }

    /** 订单列表：可按状态、类型筛选，分页，按 id 倒序 */
    @Transactional(readOnly = true)
    public PageResponse<TokenDtos.OrderView> listOrders(String status, String type, int page, int size) {
        final OrderStatus statusFilter = parseEnum(OrderStatus.class, status, "status");
        final OrderType typeFilter = parseEnum(OrderType.class, type, "type");
        Pageable pageable = PageRequest.of(Math.max(page, 0), clampSize(size), Sort.by(Sort.Direction.DESC, "id"));
        Specification<OrderRecord> spec = (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            if (statusFilter != null) {
                predicates.add(cb.equal(root.get("status"), statusFilter));
            }
            if (typeFilter != null) {
                predicates.add(cb.equal(root.get("orderType"), typeFilter));
            }
            return cb.and(predicates.toArray(new Predicate[0]));
        };
        Page<OrderRecord> orders = orderRepository.findAll(spec, pageable);

        // 批量加载关联对象，避免逐条查询
        Set<Long> userIds = new HashSet<>();
        Set<Long> tokenIds = new HashSet<>();
        for (OrderRecord order : orders.getContent()) {
            userIds.add(order.getBuyerId());
            userIds.add(order.getSellerId());
            tokenIds.add(order.getTokenId());
        }
        Map<Long, User> users = new HashMap<>();
        userRepository.findAllById(userIds).forEach(u -> users.put(u.getId(), u));
        Map<Long, Token> tokens = new HashMap<>();
        Set<Long> seriesIds = new HashSet<>();
        if (!tokenIds.isEmpty()) {
            tokenRepository.findByTokenIdIn(tokenIds).forEach(t -> {
                tokens.put(t.getTokenId(), t);
                seriesIds.add(t.getSeriesId());
            });
        }
        Map<Long, Series> seriesMap = new HashMap<>();
        seriesRepository.findAllById(seriesIds).forEach(s -> seriesMap.put(s.getId(), s));

        return PageResponse.of(orders, order -> {
            Token token = tokens.get(order.getTokenId());
            Series series = token == null ? null : seriesMap.get(token.getSeriesId());
            return viewMapper.toOrderView(order, users.get(order.getBuyerId()), users.get(order.getSellerId()), token, series);
        });
    }

    /** 平台统计（全部来自数据库实时聚合，非模拟数据） */
    @Transactional(readOnly = true)
    public AdminDtos.StatsView stats() {
        Map<String, Long> seriesByStatus = new LinkedHashMap<>();
        for (ReviewStatus status : ReviewStatus.values()) {
            seriesByStatus.put(status.name(), seriesRepository.countByReviewStatus(status));
        }
        Map<String, Long> tokensByStatus = new LinkedHashMap<>();
        for (TokenStatus status : TokenStatus.values()) {
            tokensByStatus.put(status.name(), 0L);
        }
        for (Object[] row : tokenRepository.countGroupByStatus()) {
            tokensByStatus.put(((TokenStatus) row[0]).name(), ((Number) row[1]).longValue());
        }
        Map<String, Long> ordersByType = new LinkedHashMap<>();
        for (OrderType type : OrderType.values()) {
            ordersByType.put(type.name(), orderRepository.countByOrderType(type));
        }

        return new AdminDtos.StatsView(
                userRepository.count(),
                userRepository.countByCreatorStatus(CreatorStatus.APPROVED),
                creatorApplicationRepository.countByStatus(ApplicationStatus.PENDING),
                userRepository.countByKycStatus(KycStatus.PENDING),
                seriesByStatus,
                tokensByStatus,
                orderRepository.count(),
                orderRepository.countByStatus(OrderStatus.PROCESSING),
                orderRepository.countByStatus(OrderStatus.COMPLETED),
                orderRepository.countByStatus(OrderStatus.FAILED),
                ordersByType,
                orderRepository.sumAmountByStatus(OrderStatus.COMPLETED),
                orderRepository.sumFeeByStatus(OrderStatus.COMPLETED),
                orderRepository.sumRoyaltyByStatus(OrderStatus.COMPLETED),
                orderRepository.sumSellerIncomeByStatus(OrderStatus.COMPLETED),
                blindBoxRepository.count());
    }

    private static int clampSize(int size) {
        return Math.min(Math.max(size, 1), 100);
    }

    private static <E extends Enum<E>> E parseEnum(Class<E> type, String value, String field) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Enum.valueOf(type, value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw BusinessException.badRequest("VALIDATION_ERROR", field + " 取值非法: " + value);
        }
    }
}
