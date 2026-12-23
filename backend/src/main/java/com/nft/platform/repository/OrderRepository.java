package com.nft.platform.repository;

import com.nft.platform.domain.OrderStatus;
import com.nft.platform.domain.OrderType;
import com.nft.platform.entity.OrderRecord;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/** 订单仓储。 */
public interface OrderRepository extends JpaRepository<OrderRecord, Long>, JpaSpecificationExecutor<OrderRecord> {

    Optional<OrderRecord> findByIdempotencyKey(String idempotencyKey);

    boolean existsByIdempotencyKey(String idempotencyKey);

    boolean existsByTokenIdAndStatus(Long tokenId, OrderStatus status);

    List<OrderRecord> findByStatusOrderByIdAsc(OrderStatus status);

    Page<OrderRecord> findByBuyerIdOrSellerIdOrderByIdDesc(Long buyerId, Long sellerId, Pageable pageable);

    Page<OrderRecord> findByBuyerIdOrderByIdDesc(Long buyerId, Pageable pageable);

    /*
     * 说明：Java 方法名不能与 Object.finalize 冲突，所以定稿方法命名为 completeWithTx。
     */

    /** 定稿：PROCESSING -> COMPLETED，并写入 txHash / blockNumber（只有第一次迁移会成功） */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update OrderRecord o set o.status = :completed, o.txHash = :txHash, o.blockNumber = :blockNumber, o.updatedAt = :now "
            + "where o.id = :id and o.status = :processing")
    int completeWithTx(@Param("id") Long id,
                       @Param("processing") OrderStatus processing,
                       @Param("completed") OrderStatus completed,
                       @Param("txHash") String txHash,
                       @Param("blockNumber") Long blockNumber,
                       @Param("now") LocalDateTime now);

    /** 标记失败：PROCESSING -> FAILED（只有第一次迁移会成功） */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update OrderRecord o set o.status = :failed, o.updatedAt = :now where o.id = :id and o.status = :processing")
    int markFailed(@Param("id") Long id,
                   @Param("processing") OrderStatus processing,
                   @Param("failed") OrderStatus failed,
                   @Param("now") LocalDateTime now);

    long countByStatus(OrderStatus status);

    long countByOrderType(OrderType orderType);

    @Query("select coalesce(sum(o.amountCents), 0) from OrderRecord o where o.status = :status")
    long sumAmountByStatus(@Param("status") OrderStatus status);

    @Query("select coalesce(sum(o.feeCents), 0) from OrderRecord o where o.status = :status")
    long sumFeeByStatus(@Param("status") OrderStatus status);

    @Query("select coalesce(sum(o.royaltyCents), 0) from OrderRecord o where o.status = :status")
    long sumRoyaltyByStatus(@Param("status") OrderStatus status);

    @Query("select coalesce(sum(o.sellerIncomeCents), 0) from OrderRecord o where o.status = :status")
    long sumSellerIncomeByStatus(@Param("status") OrderStatus status);

    /** 创作者收益明细：其系列下已完成订单（首购、转售、盲盒） */
    @Query("select o from OrderRecord o, Token t, Series s "
            + "where o.tokenId = t.tokenId and t.seriesId = s.id and s.creatorId = :creatorId and o.status = :status "
            + "order by o.id desc")
    List<OrderRecord> findCompletedOrdersByCreator(@Param("creatorId") Long creatorId, @Param("status") OrderStatus status);
}
