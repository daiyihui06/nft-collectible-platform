package com.nft.platform.repository;

import com.nft.platform.domain.ReviewStatus;
import com.nft.platform.entity.Series;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;

import java.util.List;

/** 藏品系列仓储。 */
public interface SeriesRepository extends JpaRepository<Series, Long>, JpaSpecificationExecutor<Series> {

    List<Series> findByCreatorIdOrderByIdDesc(Long creatorId);

    Page<Series> findByReviewStatus(ReviewStatus reviewStatus, Pageable pageable);

    long countByReviewStatus(ReviewStatus reviewStatus);

    /** 按审核状态分组统计（管理后台统计用） */
    @Query("select s.reviewStatus, count(s) from Series s group by s.reviewStatus")
    List<Object[]> countGroupByReviewStatus();
}
