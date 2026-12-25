package com.vekalet.organization;

import com.vekalet.audit.AuditEventType;
import com.vekalet.audit.AuditService;
import com.vekalet.organization.OrganizationDtos.CreateOrganizationRequest;
import com.vekalet.organization.OrganizationDtos.CreateTeamRequest;
import com.vekalet.organization.OrganizationDtos.OrganizationSummary;
import com.vekalet.organization.OrganizationDtos.TeamSummary;
import com.vekalet.organization.OrganizationDtos.UpdateOrganizationSettingsRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

@Service
public class OrganizationService {

    public static final String DEFAULT_ORG_CODE = "DEFAULT";
    public static final String DEFAULT_TEAM_CODE = "CORE";

    private final OrganizationRepository organizationRepository;
    private final TeamRepository teamRepository;
    private final AuditService auditService;
    private final Clock clock;

    public OrganizationService(
            OrganizationRepository organizationRepository,
            TeamRepository teamRepository,
            AuditService auditService,
            Clock clock
    ) {
        this.organizationRepository = organizationRepository;
        this.teamRepository = teamRepository;
        this.auditService = auditService;
        this.clock = clock;
    }

    @Transactional
    public OrganizationEntity getOrCreateDefaultOrganization() {
        return organizationRepository.findByCodeIgnoreCase(DEFAULT_ORG_CODE)
                .orElseGet(() -> organizationRepository.save(new OrganizationEntity(
                        DEFAULT_ORG_CODE, "Varsayilan Kurum", false, 90, LocalDateTime.now(clock)
                )));
    }

    @Transactional
    public TeamEntity getOrCreateDefaultTeam(Long organizationId) {
        return teamRepository.findByOrganizationIdAndCodeIgnoreCase(organizationId, DEFAULT_TEAM_CODE)
                .orElseGet(() -> teamRepository.save(new TeamEntity(
                        organizationId, DEFAULT_TEAM_CODE, "Cekirdek Muhendislik", LocalDateTime.now(clock)
                )));
    }

    @Transactional
    public OrganizationSummary createOrganization(String adminUsername, CreateOrganizationRequest request) {
        String code = request.code().trim().toUpperCase();
        if (organizationRepository.existsByCodeIgnoreCase(code)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Bu organizasyon kodu zaten mevcut: " + code);
        }
        LocalDateTime now = LocalDateTime.now(clock);
        OrganizationEntity saved = organizationRepository.save(new OrganizationEntity(
                code,
                request.name().trim(),
                request.approvalRequired(),
                request.maxDelegationDays(),
                now
        ));
        TeamEntity defaultTeam = teamRepository.save(new TeamEntity(
                saved.getId(), DEFAULT_TEAM_CODE, "Varsayilan Ekip", now
        ));

        auditService.record(
                AuditEventType.ORGANIZATION_UPDATED,
                "SUCCESS",
                adminUsername,
                saved.getCode(),
                "Yeni organizasyon olusturuldu: " + saved.getName(),
                Map.of("organizationId", saved.getId(), "approvalRequired", saved.isApprovalRequired()),
                saved.getId()
        );
        return OrganizationSummary.from(saved, List.of(defaultTeam));
    }

    @Transactional
    public OrganizationSummary updateSettings(
            String adminUsername,
            Long orgId,
            UpdateOrganizationSettingsRequest request
    ) {
        OrganizationEntity org = organizationRepository.findById(orgId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Organizasyon bulunamadi."));
        org.updateSettings(request.active(), request.approvalRequired(), request.maxDelegationDays());
        OrganizationEntity saved = organizationRepository.save(org);

        auditService.record(
                AuditEventType.ORGANIZATION_UPDATED,
                "SUCCESS",
                adminUsername,
                saved.getCode(),
                "Organizasyon ayarlari guncellendi.",
                Map.of(
                        "organizationId", saved.getId(),
                        "active", saved.isActive(),
                        "approvalRequired", saved.isApprovalRequired(),
                        "maxDelegationDays", saved.getMaxDelegationDays()
                ),
                saved.getId()
        );
        return OrganizationSummary.from(saved, teamRepository.findByOrganizationIdOrderByIdAsc(saved.getId()));
    }

    @Transactional
    public TeamSummary createTeam(String adminUsername, Long orgId, CreateTeamRequest request) {
        OrganizationEntity org = organizationRepository.findById(orgId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Organizasyon bulunamadi."));
        String code = request.code().trim().toUpperCase();
        if (teamRepository.existsByOrganizationIdAndCodeIgnoreCase(orgId, code)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Bu organizasyonda ekip kodu zaten mevcut.");
        }
        TeamEntity saved = teamRepository.save(new TeamEntity(org.getId(), code, request.name().trim(), LocalDateTime.now(clock)));
        auditService.record(
                AuditEventType.ORGANIZATION_UPDATED,
                "SUCCESS",
                adminUsername,
                org.getCode() + "/" + saved.getCode(),
                "Yeni ekip olusturuldu: " + saved.getName(),
                Map.of("organizationId", org.getId(), "teamId", saved.getId()),
                org.getId()
        );
        return TeamSummary.from(saved);
    }

    @Transactional(readOnly = true)
    public OrganizationSummary getSummary(Long orgId) {
        OrganizationEntity org = organizationRepository.findById(orgId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Organizasyon bulunamadi."));
        return OrganizationSummary.from(org, teamRepository.findByOrganizationIdOrderByIdAsc(org.getId()));
    }

    @Transactional(readOnly = true)
    public List<OrganizationSummary> listAll() {
        return organizationRepository.findAllByOrderByIdAsc().stream()
                .map(org -> OrganizationSummary.from(org, teamRepository.findByOrganizationIdOrderByIdAsc(org.getId())))
                .toList();
    }
}
