package com.nft.platform.repository;

import com.nft.platform.domain.BoxItemStatus;
import com.nft.platform.entity.BlindBoxItem;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/** 盲盒奖池仓储。 */
public interface BlindBoxItemRepository extends JpaRepository<BlindBoxItem, Long> {

    List<BlindBoxItem> findByBoxIdOrderByIdAsc(Long boxId);

    Optional<BlindBoxItem> findByTokenId(Long tokenId);

    boolean existsByTokenId(Long tokenId);

    long countByBoxIdAndStatus(Long boxId, BoxItemStatus status);

    long countByBoxId(Long boxId);

    List<BlindBoxItem> findByBoxIdAndStatusOrderByIdAsc(Long boxId, BoxItemStatus status);

    /**
     * 抽取时加悲观写锁读取当前所有 AVAILABLE 的奖品（当前读，能看到其他事务已提交的结果）。
     * 同一活动的并发抽取按主键顺序串行锁定，保证两人绝不会抽到同一件。
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select i from BlindBoxItem i where i.boxId = :boxId and i.status = :status order by i.id asc")
    List<BlindBoxItem> lockAvailable(@Param("boxId") Long boxId, @Param("status") BoxItemStatus status);

    /** 条件抢占：AVAILABLE -> DRAWN（状态与 version 同时匹配） */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update BlindBoxItem i set i.status = :drawnStatus, i.drawnBy = :drawnBy, i.drawnAt = :drawnAt, i.version = i.version + 1 "
            + "where i.id = :id and i.status = :availableStatus and i.version = :version")
    int markDrawn(@Param("id") Long id,
                  @Param("availableStatus") BoxItemStatus availableStatus,
                  @Param("version") int version,
                  @Param("drawnStatus") BoxItemStatus drawnStatus,
                  @Param("drawnBy") Long drawnBy,
                  @Param("drawnAt") LocalDateTime drawnAt);

    /** 抽取失败退款时把奖品恢复为 AVAILABLE，并清空抽取人信息 */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update BlindBoxItem i set i.status = :availableStatus, i.drawnBy = null, i.drawnAt = null, i.version = i.version + 1 "
            + "where i.id = :id and i.status = :drawnStatus")
    int restoreAvailable(@Param("id") Long id,
                         @Param("drawnStatus") BoxItemStatus drawnStatus,
                         @Param("availableStatus") BoxItemStatus availableStatus);
}
