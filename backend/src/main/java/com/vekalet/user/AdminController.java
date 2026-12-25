package com.vekalet.user;

import com.vekalet.delegation.DelegationService;
import com.vekalet.user.UserDtos.ChangeRoleRequest;
import com.vekalet.user.UserDtos.ChangeStatusRequest;
import com.vekalet.user.UserDtos.UserSummary;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RequestMapping("/api/admin")
@PreAuthorize("hasRole('ADMIN')")
@Tag(name = "Yonetim (ADMIN Provisioning)", description = "Rol atama, hesap durumu, zorunlu cikis ve Neo4j projection uzlastirma")
public class AdminController {

    private final UserService userService;
    private final DelegationService delegationService;

    public AdminController(UserService userService, DelegationService delegationService) {
        this.userService = userService;
        this.delegationService = delegationService;
    }

    @PatchMapping("/users/{id}/role")
    @Operation(
            summary = "Kullanici rolunu degistir (ADMIN)",
            description = "TEAM_LEAD/PO/USER/ADMIN atamasi yapar, authzVersion artirarak eski tokenlari aninda gecersiz kilar ve Neo4j outbox'a yazar"
    )
    public UserSummary changeRole(
            @PathVariable Long id,
            @Valid @RequestBody ChangeRoleRequest request,
            Authentication auth
    ) {
        return userService.changeUserRole(auth.getName(), id, request.role(), request.reason());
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

    @PostMapping("/graph/reconcile")
    @Operation(
            summary = "Neo4j Graph projection'ini authoritative DB ile uzlastir (ADMIN)",
            description = "Tum kullanici ve vekalet kayitlarini idempotent olarak Neo4j'ye yeniden yansitir"
    )
    public Map<String, Object> reconcileGraph(Authentication auth) {
        return delegationService.reconcileNeo4jProjection(auth.getName());
    }
}
