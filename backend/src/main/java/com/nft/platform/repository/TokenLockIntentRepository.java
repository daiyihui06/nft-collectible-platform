package com.nft.platform.repository;

import com.nft.platform.entity.TokenLockIntent;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** 锁定意图仓储：与条件抢占同一短事务写入，定稿或回滚后删除。 */
public interface TokenLockIntentRepository extends JpaRepository<TokenLockIntent, Long> {

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("delete from TokenLockIntent i where i.tokenPk = :tokenPk")
    int deleteByTokenPk(@Param("tokenPk") Long tokenPk);
}
