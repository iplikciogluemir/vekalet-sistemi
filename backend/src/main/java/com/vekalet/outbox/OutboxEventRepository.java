package com.vekalet.outbox;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;

public interface OutboxEventRepository extends JpaRepository<OutboxEventEntity, String> {

    @Query("""
            SELECT o FROM OutboxEventEntity o
            WHERE o.status = 'PENDING'
              AND o.nextAttemptAt <= :now
              AND (o.lockedUntil IS NULL OR o.lockedUntil <= :now)
            ORDER BY o.createdAt ASC
            """)
    List<OutboxEventEntity> findClaimablePending(@Param("now") Instant now, Pageable pageable);

    List<OutboxEventEntity> findByStatusOrderByCreatedAtDesc(String status);

    long countByStatus(String status);
}
