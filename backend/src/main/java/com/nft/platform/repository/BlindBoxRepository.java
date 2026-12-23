package com.nft.platform.repository;

import com.nft.platform.domain.BoxStatus;
import com.nft.platform.entity.BlindBox;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

import java.util.List;

/** 盲盒活动仓储。 */
public interface BlindBoxRepository extends JpaRepository<BlindBox, Long> {

    List<BlindBox> findByStatusInOrderByIdDesc(List<BoxStatus> statuses);

    List<BlindBox> findAllByOrderByIdDesc();

    /** 条件状态迁移（例如 ACTIVE -> ENDED），返回受影响行数 */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update BlindBox b set b.status = com.nft.platform.domain.BoxStatus.ENDED "
            + "where b.id = :boxId and b.status = com.nft.platform.domain.BoxStatus.ACTIVE")
    int markEndedIfActive(Long boxId);
}
