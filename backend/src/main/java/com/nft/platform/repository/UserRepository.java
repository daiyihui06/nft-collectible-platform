package com.nft.platform.repository;

import com.nft.platform.entity.User;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

/** 用户仓储。余额变动一律使用条件更新（扣款要求余额充足且未禁用），避免并发超扣。 */
public interface UserRepository extends JpaRepository<User, Long>, JpaSpecificationExecutor<User> {

    Optional<User> findByUsername(String username);

    boolean existsByUsername(String username);

    Optional<User> findByChainAddress(String chainAddress);

    long countByCreatorStatus(com.nft.platform.domain.CreatorStatus creatorStatus);

    long countByKycStatus(com.nft.platform.domain.KycStatus kycStatus);

    java.util.List<User> findByKycStatusOrderByIdDesc(com.nft.platform.domain.KycStatus kycStatus);

    /**
     * 条件扣款：只有余额足够且账号未禁用时才扣减。
     *
     * @return 受影响行数，0 表示余额不足或账号不可用
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update User u set u.balanceCents = u.balanceCents - :amount "
            + "where u.id = :userId and u.balanceCents >= :amount and u.disabled = false")
    int debit(@Param("userId") Long userId, @Param("amount") long amount);

    /** 入账（卖家所得 / 创作者版税 / 平台手续费 / 退款） */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update User u set u.balanceCents = u.balanceCents + :amount where u.id = :userId")
    int credit(@Param("userId") Long userId, @Param("amount") long amount);

    /** 创作者申请提交时的条件状态迁移（防止并发重复提交申请） */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update User u set u.creatorStatus = :newStatus "
            + "where u.id = :userId and u.creatorStatus in :expectedStatuses and u.disabled = false")
    int compareAndSetCreatorStatus(@Param("userId") Long userId,
                                   @Param("expectedStatuses") java.util.Collection<com.nft.platform.domain.CreatorStatus> expectedStatuses,
                                   @Param("newStatus") com.nft.platform.domain.CreatorStatus newStatus);
}
