package com.vekalet.audit;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.vekalet.config.CorrelationIdFilter;
import net.logstash.logback.marker.Markers;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Append-only persistent audit service (relational DB) + structured JSON emission to Logstash/ELK.
 * Runs in REQUIRES_NEW so security denial events persist even when the triggering request rolls back.
 */
@Service
public class AuditService {

    private static final Logger AUDIT_LOG = LoggerFactory.getLogger("com.vekalet.audit");
    private static final int MAX_PAGE_SIZE = 100;
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};

    private final AuditEventRepository repository;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    public AuditService(AuditEventRepository repository, ObjectMapper objectMapper, Clock clock) {
        this.repository = repository;
        this.objectMapper = objectMapper;
        this.clock = clock;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public AuditEvent record(
            AuditEventType eventType,
            String outcome,
            String actorUsername,
            String targetUsername,
            String summary,
            Map<String, Object> details
    ) {
        var safeDetails = details == null ? Map.<String, Object>of() : Map.copyOf(details);
        String id = UUID.randomUUID().toString();
        Instant now = Instant.now(clock);
        String traceId = MDC.get(CorrelationIdFilter.MDC_KEY);
        String sourceIp = MDC.get("clientIp");
        String detailsJson = serializeDetails(safeDetails);

        repository.save(new AuditEventEntity(
                id,
                eventType,
                outcome,
                actorUsername,
                targetUsername,
                traceId,
                sourceIp,
                summary,
                detailsJson,
                now
        ));

        var event = new AuditEvent(id, eventType, outcome, actorUsername, targetUsername, summary, safeDetails, now);

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("auditId", event.id());
        if (traceId != null && !traceId.isBlank()) {
            payload.put("traceId", traceId);
        }
        if (sourceIp != null && !sourceIp.isBlank()) {
            payload.put("sourceIp", sourceIp);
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

        return event;
    }

    @Transactional(readOnly = true)
    public List<AuditEvent> recent(int page, int size, String viewerUsername, boolean canViewAll) {
        int safePage = Math.max(page, 0);
        int safeSize = Math.clamp(size, 1, MAX_PAGE_SIZE);
        var pageable = PageRequest.of(safePage, safeSize);
        var result = canViewAll
                ? repository.findAllByOrderByCreatedAtDesc(pageable)
                : repository.findVisibleForUser(viewerUsername, pageable);

        return result.getContent().stream()
                .map(e -> new AuditEvent(
                        e.getId(),
                        e.getEventType(),
                        e.getOutcome(),
                        e.getActorUsername(),
                        e.getTargetUsername(),
                        e.getSummary(),
                        deserializeDetails(e.getDetailsJson()),
                        e.getCreatedAt()
                ))
                .toList();
    }

    @Transactional
    public void clear() {
        repository.deleteAll();
    }

    private String serializeDetails(Map<String, Object> details) {
        try {
            return objectMapper.writeValueAsString(details);
        } catch (Exception _) {
            return "{}";
        }
    }

    private Map<String, Object> deserializeDetails(String json) {
        try {
            return objectMapper.readValue(json, MAP_TYPE);
        } catch (Exception _) {
            return Map.of();
        }
    }
}
