package com.vekalet.outbox;

import jakarta.persistence.LockModeType;
import jakarta.persistence.QueryHint;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.QueryHints;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;

public interface OutboxEventRepository extends JpaRepository<OutboxEventEntity, String> {

    /**
     * Claims only head-of-line PENDING events per aggregate: an event is NEVER eligible
     * if an earlier PENDING or FAILED event still exists for the same (aggregateType, aggregateId).
     * Uses PESSIMISTIC_WRITE + SKIP_LOCKED (-2) so multiple worker instances never claim the same row.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @QueryHints(@QueryHint(name = "jakarta.persistence.lock.timeout", value = "-2"))
    @Query("""
            SELECT o FROM OutboxEventEntity o
            WHERE o.status = 'PENDING'
              AND o.nextAttemptAt <= :now
              AND (o.lockedUntil IS NULL OR o.lockedUntil <= :now)
              AND NOT EXISTS (
                  SELECT 1 FROM OutboxEventEntity prev
                  WHERE prev.aggregateType = o.aggregateType
                    AND prev.aggregateId = o.aggregateId
                    AND prev.status IN ('PENDING', 'FAILED')
                    AND (prev.createdAt < o.createdAt OR (prev.createdAt = o.createdAt AND prev.id < o.id))
              )
            ORDER BY o.createdAt ASC, o.id ASC
            """)
    List<OutboxEventEntity> findClaimableHeadOfLineForUpdate(@Param("now") Instant now, Pageable pageable);

    List<OutboxEventEntity> findByStatusOrderByCreatedAtDesc(String status);

    long countByStatus(String status);
}
