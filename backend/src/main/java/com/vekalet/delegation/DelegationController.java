package com.vekalet.delegation;

import com.vekalet.delegation.DelegationDtos.AuthorityCheckResponse;
import com.vekalet.delegation.DelegationDtos.CreateDelegationRequest;
import com.vekalet.delegation.DelegationDtos.DelegationView;
import com.vekalet.delegation.DelegationDtos.GraphSnapshot;
import com.vekalet.delegation.DelegationDtos.ProtectedActionRequest;
import com.vekalet.delegation.DelegationDtos.ProtectedActionResponse;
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
@Tag(name = "Vekalet ve Yetki Zinciri (Neo4j)", description = "Neo4j Graph tabanli vekalet verme, iptal ve dinamik yetki kontrolu")
public class DelegationController {

    private final DelegationService delegationService;

    public DelegationController(DelegationService delegationService) {
        this.delegationService = delegationService;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Vekalet ver (TEAM_LEAD -> PO)", description = "Sadece TEAM_LEAD kullanicilar PO kullanicilara tarih araligi ile vekalet verebilir")
    public DelegationView create(@Valid @RequestBody CreateDelegationRequest request, Authentication auth) {
        return delegationService.grantDelegation(auth.getName(), request);
    }

    @GetMapping
    @Operation(summary = "Tum vekaletleri listele", description = "Neo4j uzerindeki tum DELEGATED_TO iliskilerini durumlariyla dondurur")
    public List<DelegationView> listAll() {
        return delegationService.listAllDelegations();
    }

    @DeleteMapping("/{delegationId}")
    @Operation(summary = "Vekalet iptal et", description = "Aktif bir vekaleti REVOKED durumuna ceker")
    public DelegationView revoke(@PathVariable String delegationId, Authentication auth) {
        return delegationService.revokeDelegation(auth.getName(), delegationId);
    }

    @GetMapping("/check")
    @Operation(summary = "Dinamik vekalet ve yetki sorgula", description = "Neo4j Cypher sorgusuyla kullanicinin su an aktif vekaleti olup olmadigini kontrol eder")
    public AuthorityCheckResponse checkAuthority(
            @RequestParam(required = false) Long userId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime at,
            Authentication auth
    ) {
        return delegationService.checkAuthority(auth.getName(), userId, at);
    }

    @GetMapping("/graph")
    @Operation(summary = "Graph gorunumu", description = "Neo4j Person dugumleri ve DELEGATED_TO kenarlarini dondurur")
    public GraphSnapshot graph() {
        return delegationService.graphSnapshot();
    }

    @PostMapping("/protected-action")
    @Operation(summary = "Korumali islem simule et", description = "TEAM_LEAD veya Neo4j uzerinde aktif vekaleti olan PO tarafindan calistirilabilir")
    public ProtectedActionResponse executeProtectedAction(
            @Valid @RequestBody ProtectedActionRequest request,
            Authentication auth
    ) {
        return delegationService.executeProtectedAction(auth.getName(), request);
    }
}
