package com.vekalet.audit;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface AuditEventRepository extends JpaRepository<AuditEventEntity, String> {

    Page<AuditEventEntity> findAllByOrderByCreatedAtDesc(Pageable pageable);

    @Query("""
            SELECT a FROM AuditEventEntity a
            WHERE LOWER(a.actorUsername) = LOWER(:username)
               OR LOWER(a.targetUsername) = LOWER(:username)
            ORDER BY a.createdAt DESC
            """)
    Page<AuditEventEntity> findVisibleForUser(@Param("username") String username, Pageable pageable);
}
