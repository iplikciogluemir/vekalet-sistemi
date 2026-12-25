package com.vekalet.organization;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface TeamRepository extends JpaRepository<TeamEntity, Long> {
    List<TeamEntity> findByOrganizationIdOrderByIdAsc(Long organizationId);

    Optional<TeamEntity> findByOrganizationIdAndCodeIgnoreCase(Long organizationId, String code);

    boolean existsByOrganizationIdAndCodeIgnoreCase(Long organizationId, String code);
}
