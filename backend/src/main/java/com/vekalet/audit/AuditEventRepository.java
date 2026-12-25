package com.vekalet.audit;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface AuditEventRepository extends JpaRepository<AuditEventEntity, String> {

    @Query("""
            SELECT a FROM AuditEventEntity a
            WHERE (:eventType IS NULL OR a.eventType = :eventType)
              AND (:outcome IS NULL OR UPPER(a.outcome) = UPPER(:outcome))
              AND (:actor IS NULL OR LOWER(a.actorUsername) LIKE LOWER(CONCAT('%', :actor, '%')))
            ORDER BY a.createdAt DESC
            """)
    Page<AuditEventEntity> searchAll(
            @Param("eventType") AuditEventType eventType,
            @Param("outcome") String outcome,
            @Param("actor") String actor,
            Pageable pageable
    );

    @Query("""
            SELECT a FROM AuditEventEntity a
            WHERE a.organizationId = :orgId
              AND (:eventType IS NULL OR a.eventType = :eventType)
              AND (:outcome IS NULL OR UPPER(a.outcome) = UPPER(:outcome))
              AND (:actor IS NULL OR LOWER(a.actorUsername) LIKE LOWER(CONCAT('%', :actor, '%')))
            ORDER BY a.createdAt DESC
            """)
    Page<AuditEventEntity> searchByOrganization(
            @Param("orgId") Long orgId,
            @Param("eventType") AuditEventType eventType,
            @Param("outcome") String outcome,
            @Param("actor") String actor,
            Pageable pageable
    );

    @Query("""
            SELECT a FROM AuditEventEntity a
            WHERE (LOWER(a.actorUsername) = LOWER(:username) OR LOWER(a.targetUsername) = LOWER(:username))
              AND (:eventType IS NULL OR a.eventType = :eventType)
              AND (:outcome IS NULL OR UPPER(a.outcome) = UPPER(:outcome))
            ORDER BY a.createdAt DESC
            """)
    Page<AuditEventEntity> searchForUser(
            @Param("username") String username,
            @Param("eventType") AuditEventType eventType,
            @Param("outcome") String outcome,
            Pageable pageable
    );
}
