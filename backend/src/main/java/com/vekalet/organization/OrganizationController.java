package com.vekalet.organization;

import com.vekalet.delegation.DelegationService;
import com.vekalet.organization.OrganizationDtos.CreateOrganizationRequest;
import com.vekalet.organization.OrganizationDtos.CreateTeamRequest;
import com.vekalet.organization.OrganizationDtos.OrganizationSummary;
import com.vekalet.organization.OrganizationDtos.TeamSummary;
import com.vekalet.organization.OrganizationDtos.UpdateOrganizationSettingsRequest;
import com.vekalet.user.UserEntity;
import com.vekalet.user.UserRepository;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

@RestController
@Tag(name = "Organizasyon & Ekip (Multi-Tenant)", description = "Kurumsal organizasyon, ekip ve onay politikasi yonetimi")
public class OrganizationController {

    private final OrganizationService organizationService;
    private final DelegationService delegationService;
    private final UserRepository userRepository;

    public OrganizationController(
            OrganizationService organizationService,
            DelegationService delegationService,
            UserRepository userRepository
    ) {
        this.organizationService = organizationService;
        this.delegationService = delegationService;
        this.userRepository = userRepository;
    }

    @GetMapping("/api/organizations/current")
    @Operation(summary = "Kullanicinin kendi organizasyonu ve ekipleri")
    public OrganizationSummary current(Authentication auth) {
        UserEntity user = userRepository.findByUsernameIgnoreCase(auth.getName())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Kullanici bulunamadi."));
        return organizationService.getSummary(user.getOrganizationId());
    }

    @PostMapping("/api/organizations/current/teams")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Organizasyonda yeni ekip olustur (TEAM_LEAD, aktif vekaletli PO veya ADMIN)")
    public TeamSummary createTeamWithAuthority(
            @Valid @RequestBody CreateTeamRequest request,
            Authentication auth
    ) {
        UserEntity user = userRepository.findByUsernameIgnoreCase(auth.getName())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Kullanici bulunamadi."));
        if (!delegationService.hasActiveTeamLeadAuthorityInOrg(auth.getName(), user.getOrganizationId())) {
            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN,
                    "Ekip olusturma islemi icin TEAM_LEAD rolu, aktif bir TEAM_LEAD vekaleti veya ADMIN yetkisi gereklidir."
            );
        }
        return organizationService.createTeam(auth.getName(), user.getOrganizationId(), request);
    }

    @GetMapping("/api/admin/organizations")
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(summary = "Tum organizasyonlari listele (ADMIN)")
    public List<OrganizationSummary> listAll() {
        return organizationService.listAll();
    }

    @PostMapping("/api/admin/organizations")
    @PreAuthorize("hasRole('ADMIN')")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Yeni organizasyon olustur (ADMIN)")
    public OrganizationSummary create(@Valid @RequestBody CreateOrganizationRequest request, Authentication auth) {
        return organizationService.createOrganization(auth.getName(), request);
    }

    @PatchMapping("/api/admin/organizations/{id}/settings")
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(summary = "Organizasyon ayarlarini (onay zorunlulugu, maksimum sure, aktiflik) guncelle (ADMIN)")
    public OrganizationSummary updateSettings(
            @PathVariable Long id,
            @Valid @RequestBody UpdateOrganizationSettingsRequest request,
            Authentication auth
    ) {
        return organizationService.updateSettings(auth.getName(), id, request);
    }

    @PostMapping("/api/admin/organizations/{orgId}/teams")
    @PreAuthorize("hasRole('ADMIN')")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Organizasyona yeni ekip ekle (ADMIN)")
    public TeamSummary createTeam(
            @PathVariable Long orgId,
            @Valid @RequestBody CreateTeamRequest request,
            Authentication auth
    ) {
        return organizationService.createTeam(auth.getName(), orgId, request);
    }
}
