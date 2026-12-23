package com.nft.platform.repository;

import com.nft.platform.domain.TokenStatus;
import com.nft.platform.entity.Token;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * 藏品仓储。
 *
 * <p>所有状态迁移均采用乐观锁条件更新：WHERE 当前状态 = 期望值 AND version = 读取时的版本，
 * 更新成功 version + 1；受影响行数为 0 说明被并发修改，由调用方决定返回 409 或重试。</p>
 */
public interface TokenRepository extends JpaRepository<Token, Long> {

    Optional<Token> findByTokenId(Long tokenId);

    List<Token> findBySeriesIdOrderByIdAsc(Long seriesId);

    List<Token> findByTokenIdIn(Collection<Long> tokenIds);

    long countBySeriesIdAndStatus(Long seriesId, TokenStatus status);

    List<Token> findByOwnerIdAndStatusInOrderByIdDesc(Long ownerId, Collection<TokenStatus> statuses);

    List<Token> findByStatusOrderByIdAsc(TokenStatus status);

    /** 某系列的剩余可售份数（ON_SALE 状态数量） */
    long countBySeriesIdAndStatusIn(Long seriesId, Collection<TokenStatus> statuses);

    @Query("select t.status, count(t) from Token t group by t.status")
    List<Object[]> countGroupByStatus();

    /** 通用条件状态迁移（乐观锁：状态 + version 同时匹配） */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update Token t set t.status = :newStatus, t.version = t.version + 1, t.updatedAt = :now "
            + "where t.id = :id and t.status = :expectedStatus and t.version = :version")
    int compareAndSetStatus(@Param("id") Long id,
                            @Param("expectedStatus") TokenStatus expectedStatus,
                            @Param("version") int version,
                            @Param("newStatus") TokenStatus newStatus,
                            @Param("now") LocalDateTime now);

    /**
     * 购买流程第 2 步：条件更新抢占 token（状态、version、持有者同时匹配才改成锁定态）。
     *
     * @return 1 抢占成功；0 已被其他请求抢占或状态已变化
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update Token t set t.status = :lockedStatus, t.version = t.version + 1, t.updatedAt = :now "
            + "where t.id = :id and t.status = :expectedStatus and t.version = :version and t.ownerId = :expectedOwnerId")
    int lockForPurchase(@Param("id") Long id,
                        @Param("expectedStatus") TokenStatus expectedStatus,
                        @Param("version") int version,
                        @Param("expectedOwnerId") Long expectedOwnerId,
                        @Param("lockedStatus") TokenStatus lockedStatus,
                        @Param("now") LocalDateTime now);

    /**
     * 通用抢占锁定：状态 + version + 持有者同时匹配才改成锁定态（转赠 OWNED→LOCKED、盲盒入池 ON_SALE→LOCKED）。
     *
     * @return 1 抢占成功；0 已被其他请求修改或状态已变化
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update Token t set t.status = :lockedStatus, t.version = t.version + 1, t.updatedAt = :now "
            + "where t.id = :id and t.status = :expectedStatus and t.version = :version and t.ownerId = :expectedOwnerId")
    int lockToken(@Param("id") Long id,
                  @Param("expectedStatus") TokenStatus expectedStatus,
                  @Param("version") int version,
                  @Param("expectedOwnerId") Long expectedOwnerId,
                  @Param("lockedStatus") TokenStatus lockedStatus,
                  @Param("now") LocalDateTime now);

    /**
     * 链上转移成功后的定稿：持有者变更为新持有者，同时清空挂牌价，version + 1。
     * 前置条件：当前状态与当前持有者仍与预期一致。
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update Token t set t.status = :newStatus, t.ownerId = :newOwnerId, t.resalePriceCents = null, "
            + "t.version = t.version + 1, t.updatedAt = :now "
            + "where t.id = :id and t.status = :expectedStatus and t.ownerId = :expectedOwnerId")
    int transferOwnership(@Param("id") Long id,
                          @Param("expectedStatus") TokenStatus expectedStatus,
                          @Param("expectedOwnerId") Long expectedOwnerId,
                          @Param("newStatus") TokenStatus newStatus,
                          @Param("newOwnerId") Long newOwnerId,
                          @Param("now") LocalDateTime now);

    /** 链上转移失败后的解锁：只恢复状态，持有者与挂牌价保持不变，version + 1 */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update Token t set t.status = :restoredStatus, t.version = t.version + 1, t.updatedAt = :now "
            + "where t.id = :id and t.status = :expectedStatus and t.ownerId = :expectedOwnerId")
    int restoreStatus(@Param("id") Long id,
                      @Param("expectedStatus") TokenStatus expectedStatus,
                      @Param("expectedOwnerId") Long expectedOwnerId,
                      @Param("restoredStatus") TokenStatus restoredStatus,
                      @Param("now") LocalDateTime now);

    /** 挂牌：OWNED -> LISTED 并写入挂牌价（乐观锁：状态 + version + 持有者匹配） */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update Token t set t.status = :listedStatus, t.resalePriceCents = :priceCents, t.version = t.version + 1, t.updatedAt = :now "
            + "where t.id = :id and t.status = :expectedStatus and t.version = :version and t.ownerId = :ownerId")
    int listForSale(@Param("id") Long id,
                    @Param("expectedStatus") TokenStatus expectedStatus,
                    @Param("version") int version,
                    @Param("ownerId") Long ownerId,
                    @Param("listedStatus") TokenStatus listedStatus,
                    @Param("priceCents") long priceCents,
                    @Param("now") LocalDateTime now);

    /** 下架：LISTED -> OWNED 并清空挂牌价（乐观锁：状态 + version + 持有者匹配） */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update Token t set t.status = :ownedStatus, t.resalePriceCents = null, t.version = t.version + 1, t.updatedAt = :now "
            + "where t.id = :id and t.status = :expectedStatus and t.version = :version and t.ownerId = :ownerId")
    int unlist(@Param("id") Long id,
               @Param("expectedStatus") TokenStatus expectedStatus,
               @Param("version") int version,
               @Param("ownerId") Long ownerId,
               @Param("ownedStatus") TokenStatus ownedStatus,
               @Param("now") LocalDateTime now);
}
