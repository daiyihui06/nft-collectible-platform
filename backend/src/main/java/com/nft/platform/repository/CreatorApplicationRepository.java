package com.nft.platform.repository;

import com.nft.platform.domain.ApplicationStatus;
import com.nft.platform.entity.CreatorApplication;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

/** 创作者申请审核记录仓储。 */
public interface CreatorApplicationRepository extends JpaRepository<CreatorApplication, Long> {

    List<CreatorApplication> findByStatusOrderByIdDesc(ApplicationStatus status);

    List<CreatorApplication> findAllByOrderByIdDesc();

    long countByStatus(ApplicationStatus status);
}
