package com.vekalet.audit;

import java.time.Instant;
import java.util.Map;

public record AuditEvent(
        String id,
        AuditEventType eventType,
        String outcome,
        String actorUsername,
        String targetUsername,
        String summary,
        Map<String, Object> details,
        Instant timestamp
) {
}
