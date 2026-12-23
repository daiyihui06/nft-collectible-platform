package com.nft.platform.repository;

import com.nft.platform.entity.TransferRecord;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;

/** 流转记录仓储。 */
public interface TransferRecordRepository extends JpaRepository<TransferRecord, Long> {

    List<TransferRecord> findByTokenIdOrderByIdDesc(Long tokenId);

    List<TransferRecord> findByTokenIdInOrderByIdDesc(Collection<Long> tokenIds);
}
