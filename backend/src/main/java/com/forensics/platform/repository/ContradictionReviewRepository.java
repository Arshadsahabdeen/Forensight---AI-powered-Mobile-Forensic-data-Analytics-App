package com.forensics.platform.repository;

import com.forensics.platform.entity.ContradictionReview;
import org.springframework.data.domain.Slice;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ContradictionReviewRepository extends JpaRepository<ContradictionReview, Long> {
    @Query("""
            select r from ContradictionReview r
            where r.investigationCase.id = :caseId and r.findingKey = :key
            order by r.id desc
            """)
    Slice<ContradictionReview> history(@Param("caseId") long caseId, @Param("key") String key, Pageable page);
}
