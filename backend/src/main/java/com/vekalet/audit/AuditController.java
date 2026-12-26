package com.vekalet.audit;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/audit")
@Tag(name = "Denetim (Kalici Audit + ELK)", description = "Organizasyon kapsamli kalici denetim arama ve CSV disa aktarma")
public class AuditController {

    private final AuditService auditService;

    public AuditController(AuditService auditService) {
        this.auditService = auditService;
    }

    @GetMapping("/recent")
    @Operation(summary = "Kalici denetim kayitlarini ara ve listele (sayfali + filtreli)")
    public List<AuditEvent> recent(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "25") int limit,
            @RequestParam(required = false) AuditEventType eventType,
            @RequestParam(required = false) String outcome,
            @RequestParam(required = false) String actor,
            Authentication authentication
    ) {
        return auditService.search(authentication.getName(), page, limit, eventType, outcome, actor);
    }

    @GetMapping(value = "/export", produces = "text/csv")
    @PreAuthorize("hasAnyRole('ADMIN','TEAM_LEAD')")
    @Operation(summary = "Denetim kayitlarini CSV olarak disa aktar (ADMIN/TEAM_LEAD, sayfali, max 10000 satir)")
    public ResponseEntity<String> exportCsv(
            @RequestParam(required = false) AuditEventType eventType,
            @RequestParam(required = false) String outcome,
            @RequestParam(required = false) String actor,
            Authentication authentication
    ) {
        AuditService.CsvExportResult export = auditService.exportCsvDetailed(authentication.getName(), eventType, outcome, actor);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"vekalet-audit-export.csv\"")
                .header("X-Export-Count", String.valueOf(export.rowCount()))
                .header("X-Export-Limit", String.valueOf(export.maxRows()))
                .header("X-Export-Truncated", String.valueOf(export.truncated()))
                .contentType(MediaType.parseMediaType("text/csv; charset=UTF-8"))
                .body(export.csv());
    }
}
