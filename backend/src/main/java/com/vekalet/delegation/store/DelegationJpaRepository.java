package com.vekalet.delegation.store;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.List;

public interface DelegationJpaRepository extends JpaRepository<DelegationEntity, String> {

    @Query("""
            SELECT COUNT(d) > 0 FROM DelegationEntity d
            WHERE d.grantorId = :grantorId
              AND d.delegateId = :delegateId
              AND d.status = 'ACTIVE'
              AND d.approvalStatus <> 'REJECTED'
              AND d.startDate < :endDate
              AND d.endDate > :startDate
            """)
    boolean existsActiveOverlap(
            @Param("grantorId") Long grantorId,
            @Param("delegateId") Long delegateId,
            @Param("startDate") LocalDateTime startDate,
            @Param("endDate") LocalDateTime endDate
    );

    @Query("""
            SELECT COUNT(d) > 0 FROM DelegationEntity d
            WHERE d.grantorId = :fromId
              AND d.delegateId = :toId
              AND d.status = 'ACTIVE'
              AND d.approvalStatus <> 'REJECTED'
              AND d.startDate < :endDate
              AND d.endDate > :startDate
            """)
    boolean existsOverlappingActiveEdge(
            @Param("fromId") Long fromId,
            @Param("toId") Long toId,
            @Param("startDate") LocalDateTime startDate,
            @Param("endDate") LocalDateTime endDate
    );

    @Query("""
            SELECT COUNT(d) > 0 FROM DelegationEntity d
            WHERE d.grantorId = :grantorId
              AND d.delegateId = :delegateId
              AND d.id <> :excludeId
              AND d.status = 'ACTIVE'
              AND d.approvalStatus = 'APPROVED'
              AND d.startDate < :endDate
              AND d.endDate > :startDate
            """)
    boolean existsActiveApprovedOverlapExcluding(
            @Param("grantorId") Long grantorId,
            @Param("delegateId") Long delegateId,
            @Param("excludeId") String excludeId,
            @Param("startDate") LocalDateTime startDate,
            @Param("endDate") LocalDateTime endDate
    );

    @Query("""
            SELECT d FROM DelegationEntity d
            WHERE d.status = 'ACTIVE'
              AND d.endDate > :now
              AND (d.grantorId = :userId OR d.delegateId = :userId)
            """)
    List<DelegationEntity> findActiveInvolvingUser(@Param("userId") Long userId, @Param("now") LocalDateTime now);

    List<DelegationEntity> findAllByOrderByCreatedAtDesc();

    List<DelegationEntity> findByOrganizationIdOrderByCreatedAtDesc(Long organizationId);

    List<DelegationEntity> findByGrantorIdOrDelegateIdOrderByCreatedAtDesc(Long grantorId, Long delegateId);
}
