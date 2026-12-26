package com.vekalet.user;

import com.vekalet.delegation.DelegationService;
import com.vekalet.outbox.OutboxEventEntity;
import com.vekalet.outbox.OutboxService;
import com.vekalet.user.UserDtos.AdminProvisionUserRequest;
import com.vekalet.user.UserDtos.ChangeOrganizationRequest;
import com.vekalet.user.UserDtos.ChangeRoleRequest;
import com.vekalet.user.UserDtos.ChangeStatusRequest;
import com.vekalet.user.UserDtos.UserSummary;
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
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/admin")
@PreAuthorize("hasRole('ADMIN')")
@Tag(name = "Yonetim (ADMIN Provisioning)", description = "Rol/organizasyon atama, MFA sifirlama, dead-letter outbox replay ve Neo4j uzlastirma")
public class AdminController {

    private final UserService userService;
    private final DelegationService delegationService;
    private final OutboxService outboxService;

    public AdminController(
            UserService userService,
            DelegationService delegationService,
            OutboxService outboxService
    ) {
        this.userService = userService;
        this.delegationService = delegationService;
        this.outboxService = outboxService;
    }

    @PostMapping("/users")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Kurumsal kullanici olustur — rol/organizasyon/ekip atamasiyla (ADMIN)")
    public UserSummary provisionUser(
            @Valid @RequestBody AdminProvisionUserRequest request,
            Authentication auth
    ) {
        return userService.adminProvisionUser(auth.getName(), request);
    }

    @PatchMapping("/users/{id}/role")
    @Operation(summary = "Kullanici rolunu degistir (ADMIN)")
    public UserSummary changeRole(
            @PathVariable Long id,
            @Valid @RequestBody ChangeRoleRequest request,
            Authentication auth
    ) {
        return userService.changeUserRole(auth.getName(), id, request.role(), request.reason());
    }

    @PatchMapping("/users/{id}/organization")
    @Operation(summary = "Kullanicinin organizasyon/ekip baglantisini guncelle (ADMIN)")
    public UserSummary changeOrganization(
            @PathVariable Long id,
            @Valid @RequestBody ChangeOrganizationRequest request,
            Authentication auth
    ) {
        return userService.changeUserOrganization(auth.getName(), id, request.organizationId(), request.teamId());
    }

    @PatchMapping("/users/{id}/status")
    @Operation(summary = "Hesabi aktif/pasif yap (ADMIN)")
    public UserSummary changeStatus(
            @PathVariable Long id,
            @Valid @RequestBody ChangeStatusRequest request,
            Authentication auth
    ) {
        return userService.changeUserStatus(auth.getName(), id, request.enabled(), request.reason());
    }

    @PostMapping("/users/{id}/force-logout")
    @Operation(summary = "Kullanicinin tum aktif oturumlarini sonlandir (ADMIN)")
    public UserSummary forceLogout(@PathVariable Long id, Authentication auth) {
        return userService.forceLogout(auth.getName(), id);
    }

    @PostMapping("/users/{id}/mfa-reset")
    @Operation(summary = "Kullanicinin MFA ayarini sifirla (ADMIN)")
    public UserSummary resetMfa(@PathVariable Long id, Authentication auth) {
        return userService.adminResetMfa(auth.getName(), id);
    }

    @PostMapping("/graph/reconcile")
    @Operation(summary = "Neo4j Graph projection'ini authoritative DB ile uzlastir (ADMIN)")
    public Map<String, Object> reconcileGraph(Authentication auth) {
        return delegationService.reconcileNeo4jProjection(auth.getName());
    }

    @GetMapping("/outbox/failed")
    @Operation(summary = "Basarisiz (dead-letter) outbox olaylarini incele (ADMIN)")
    public List<OutboxEventEntity> failedOutboxEvents() {
        return outboxService.listFailedEvents();
    }

    @PostMapping("/outbox/{id}/replay")
    @Operation(summary = "Dead-letter outbox olayini yeniden kuyruga al ve isle (ADMIN)")
    public Map<String, Object> replayOutboxEvent(@PathVariable String id) {
        return outboxService.replayFailedEvent(id);
    }
}
