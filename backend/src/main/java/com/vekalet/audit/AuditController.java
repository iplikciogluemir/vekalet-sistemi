package com.vekalet.audit;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/audit")
@Tag(name = "Denetim (Kalici Audit + ELK)", description = "Kalici iliskisel veritabanindan okunan ve ELK'ye akan denetim olaylari")
public class AuditController {

    private final AuditService auditService;

    public AuditController(AuditService auditService) {
        this.auditService = auditService;
    }

    @GetMapping("/recent")
    @Operation(
            summary = "Kalici denetim kayitlari (sayfali)",
            description = "ADMIN/TEAM_LEAD tum sistem olaylarini, diger roller yalnizca kendilerini ilgilendiren kayitlari gorur"
    )
    public List<AuditEvent> recent(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "25") int limit,
            Authentication authentication
    ) {
        boolean canViewAll = authentication.getAuthorities().stream()
                .anyMatch(a -> "ROLE_ADMIN".equals(a.getAuthority()) || "ROLE_TEAM_LEAD".equals(a.getAuthority()));
        return auditService.recent(page, limit, authentication.getName(), canViewAll);
    }
}
