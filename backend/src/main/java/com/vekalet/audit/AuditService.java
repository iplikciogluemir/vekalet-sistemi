package com.vekalet.audit;

import com.vekalet.config.CorrelationIdFilter;
import net.logstash.logback.marker.Markers;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedDeque;

/**
 * Emits structured JSON audit logs via Logback -> Logstash (ELK) and keeps
 * a bounded in-memory ring buffer so authorized users can inspect recent activity.
 * Never logs passwords, JWTs, secrets, or unnecessary PII.
 */
@Service
public class AuditService {

    private static final Logger AUDIT_LOG = LoggerFactory.getLogger("com.vekalet.audit");
    private static final int MAX_RECENT_EVENTS = 100;

    private final Clock clock;
    private final Deque<AuditEvent> recentEvents = new ConcurrentLinkedDeque<>();

    public AuditService(Clock clock) {
        this.clock = clock;
    }

    public AuditEvent record(
            AuditEventType eventType,
            String outcome,
            String actorUsername,
            String targetUsername,
            String summary,
            Map<String, Object> details
    ) {
        var safeDetails = details == null ? Map.<String, Object>of() : Map.copyOf(details);
        var event = new AuditEvent(
                UUID.randomUUID().toString(),
                eventType,
                outcome,
                actorUsername,
                targetUsername,
                summary,
                safeDetails,
                Instant.now(clock)
        );

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("auditId", event.id());
        String traceId = MDC.get(CorrelationIdFilter.MDC_KEY);
        if (traceId != null && !traceId.isBlank()) {
            payload.put("traceId", traceId);
        }
        payload.put("eventType", event.eventType().name());
        payload.put("outcome", event.outcome());
        payload.put("actor", event.actorUsername());
        if (event.targetUsername() != null) {
            payload.put("target", event.targetUsername());
        }
        payload.put("summary", event.summary());
        payload.put("details", safeDetails);
        payload.put("eventTimestamp", event.timestamp().toString());

        AUDIT_LOG.info(Markers.appendEntries(payload), "[{}] {} | actor={} target={} | {}",
                event.eventType(), event.outcome(), event.actorUsername(),
                event.targetUsername() == null ? "-" : event.targetUsername(), event.summary());

        recentEvents.addFirst(event);
        while (recentEvents.size() > MAX_RECENT_EVENTS) {
            recentEvents.pollLast();
        }
        return event;
    }

    public List<AuditEvent> recent(int limit, String viewerUsername, boolean canViewAll) {
        int capped = Math.clamp(limit, 1, MAX_RECENT_EVENTS);
        List<AuditEvent> result = new ArrayList<>(capped);
        for (AuditEvent event : recentEvents) {
            boolean allowed = canViewAll
                    || viewerUsername.equalsIgnoreCase(event.actorUsername())
                    || (event.targetUsername() != null && viewerUsername.equalsIgnoreCase(event.targetUsername()));
            if (allowed) {
                result.add(event);
                if (result.size() >= capped) {
                    break;
                }
            }
        }
        return result;
    }

    public void clear() {
        recentEvents.clear();
    }
}
