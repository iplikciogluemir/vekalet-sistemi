package com.vekalet.audit;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/audit")
@Tag(name = "Denetim (ELK Audit)", description = "Logstash uzerinden ELK'ye akan canli denetim olaylari")
public class AuditController {

    private final AuditService auditService;

    public AuditController(AuditService auditService) {
        this.auditService = auditService;
    }

    @GetMapping("/recent")
    @Operation(summary = "Son denetim kayitlari", description = "Logstash/ELK'ye gonderilen son olaylari dondurur")
    public List<AuditEvent> recent(@RequestParam(defaultValue = "25") int limit) {
        return auditService.recent(limit);
    }
}
