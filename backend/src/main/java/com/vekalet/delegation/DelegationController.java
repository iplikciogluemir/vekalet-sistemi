package com.vekalet.delegation;

import com.vekalet.delegation.DelegationDtos.AuthorityCheckResponse;
import com.vekalet.delegation.DelegationDtos.CreateDelegationRequest;
import com.vekalet.delegation.DelegationDtos.DelegationView;
import com.vekalet.delegation.DelegationDtos.GraphSnapshot;
import com.vekalet.delegation.DelegationDtos.ProtectedActionRequest;
import com.vekalet.delegation.DelegationDtos.ProtectedActionResponse;
import com.vekalet.delegation.DelegationDtos.RejectDelegationRequest;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDateTime;
import java.util.List;

@RestController
@RequestMapping("/api/delegations")
@Tag(name = "Vekalet ve Yetki Zinciri (Neo4j)", description = "Multi-org izolasyonlu, onay akisli ve Neo4j Graph tabanli vekalet yonetimi")
public class DelegationController {

    private final DelegationService delegationService;

    public DelegationController(DelegationService delegationService) {
        this.delegationService = delegationService;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Vekalet ver / talep olustur (TEAM_LEAD -> PO)")
    public DelegationView create(@Valid @RequestBody CreateDelegationRequest request, Authentication auth) {
        return delegationService.grantDelegation(auth.getName(), request);
    }

    @PostMapping("/{delegationId}/approve")
    @Operation(summary = "Onay bekleyen vekalet talebini onayla (Separation of Duties)")
    public DelegationView approve(@PathVariable String delegationId, Authentication auth) {
        return delegationService.approveDelegation(auth.getName(), delegationId);
    }

    @PostMapping("/{delegationId}/reject")
    @Operation(summary = "Onay bekleyen vekalet talebini reddet")
    public DelegationView reject(
            @PathVariable String delegationId,
            @Valid @RequestBody RejectDelegationRequest request,
            Authentication auth
    ) {
        return delegationService.rejectDelegation(auth.getName(), delegationId, request.reason());
    }

    @GetMapping
    @Operation(summary = "Yetkili vekaletleri listele (organizasyon/sahiplik kapsamli)")
    public List<DelegationView> listAll(Authentication auth) {
        return delegationService.listDelegationsForActor(auth.getName());
    }

    @DeleteMapping("/{delegationId}")
    @Operation(summary = "Vekalet iptal et (vekaleti veren TEAM_LEAD veya ADMIN)")
    public DelegationView revoke(
            @PathVariable String delegationId,
            @RequestParam(required = false) String reason,
            Authentication auth
    ) {
        return delegationService.revokeDelegation(auth.getName(), delegationId, reason);
    }

    @GetMapping("/check")
    @Operation(summary = "Dinamik vekalet ve yetki sorgula")
    public AuthorityCheckResponse checkAuthority(
            @RequestParam(required = false) Long userId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime at,
            Authentication auth
    ) {
        return delegationService.checkAuthority(auth.getName(), userId, at);
    }

    @GetMapping("/graph")
    @Operation(summary = "Graph gorunumu (organizasyon kapsamli)")
    public GraphSnapshot graph(Authentication auth) {
        return delegationService.graphSnapshotForActor(auth.getName());
    }

    @PostMapping("/protected-action")
    @Operation(summary = "Korumali islem simule et")
    public ProtectedActionResponse executeProtectedAction(
            @Valid @RequestBody ProtectedActionRequest request,
            Authentication auth
    ) {
        return delegationService.executeProtectedAction(auth.getName(), request);
    }
}
