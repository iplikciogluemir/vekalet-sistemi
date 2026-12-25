package com.vekalet.organization;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.time.LocalDateTime;
import java.util.List;

public final class OrganizationDtos {

    private OrganizationDtos() {
    }

    public record CreateOrganizationRequest(
            @NotBlank @Size(min = 2, max = 64) String code,
            @NotBlank @Size(min = 2, max = 128) String name,
            boolean approvalRequired,
            @Min(1) @Max(365) int maxDelegationDays
    ) {
    }

    public record UpdateOrganizationSettingsRequest(
            Boolean active,
            Boolean approvalRequired,
            @Min(1) @Max(365) Integer maxDelegationDays
    ) {
    }

    public record CreateTeamRequest(
            @NotBlank @Size(min = 2, max = 64) String code,
            @NotBlank @Size(min = 2, max = 128) String name
    ) {
    }

    public record TeamSummary(
            Long id,
            Long organizationId,
            String code,
            String name,
            LocalDateTime createdAt
    ) {
        public static TeamSummary from(TeamEntity entity) {
            return new TeamSummary(
                    entity.getId(),
                    entity.getOrganizationId(),
                    entity.getCode(),
                    entity.getName(),
                    entity.getCreatedAt()
            );
        }
    }

    public record OrganizationSummary(
            Long id,
            String code,
            String name,
            boolean active,
            boolean approvalRequired,
            int maxDelegationDays,
            LocalDateTime createdAt,
            List<TeamSummary> teams
    ) {
        public static OrganizationSummary from(OrganizationEntity entity, List<TeamEntity> teams) {
            return new OrganizationSummary(
                    entity.getId(),
                    entity.getCode(),
                    entity.getName(),
                    entity.isActive(),
                    entity.isApprovalRequired(),
                    entity.getMaxDelegationDays(),
                    entity.getCreatedAt(),
                    teams.stream().map(TeamSummary::from).toList()
            );
        }
    }
}
