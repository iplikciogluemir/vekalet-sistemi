package com.vekalet.audit;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.vekalet.config.CorrelationIdFilter;
import com.vekalet.user.RoleName;
import com.vekalet.user.UserEntity;
import com.vekalet.user.UserRepository;
import net.logstash.logback.marker.Markers;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.data.domain.Page;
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

@Service
public class AuditService {

    private static final Logger AUDIT_LOG = LoggerFactory.getLogger("com.vekalet.audit");
    private static final int MAX_PAGE_SIZE = 100;
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};

    private final AuditEventRepository repository;
    private final UserRepository userRepository;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    public AuditService(
            AuditEventRepository repository,
            UserRepository userRepository,
            ObjectMapper objectMapper,
            Clock clock
    ) {
        this.repository = repository;
        this.userRepository = userRepository;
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
        return record(eventType, outcome, actorUsername, targetUsername, summary, details, null);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public AuditEvent record(
            AuditEventType eventType,
            String outcome,
            String actorUsername,
            String targetUsername,
            String summary,
            Map<String, Object> details,
            Long organizationId
    ) {
        var safeDetails = details == null ? Map.<String, Object>of() : Map.copyOf(details);
        String id = UUID.randomUUID().toString();
        Instant now = Instant.now(clock);
        String traceId = MDC.get(CorrelationIdFilter.MDC_KEY);
        String sourceIp = MDC.get("clientIp");
        String detailsJson = serializeDetails(safeDetails);

        repository.save(new AuditEventEntity(
                id,
                organizationId,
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
        if (organizationId != null) {
            payload.put("organizationId", organizationId);
        }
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
    public List<AuditEvent> search(
            String viewerUsername,
            int page,
            int size,
            AuditEventType eventType,
            String outcome,
            String actorFilter
    ) {
        UserEntity viewer = userRepository.findByUsernameIgnoreCase(viewerUsername).orElse(null);
        int safePage = Math.max(page, 0);
        int safeSize = Math.clamp(size, 1, MAX_PAGE_SIZE);
        var pageable = PageRequest.of(safePage, safeSize);
        String cleanOutcome = (outcome != null && !outcome.isBlank()) ? outcome.trim() : null;
        String cleanActor = (actorFilter != null && !actorFilter.isBlank()) ? actorFilter.trim() : null;

        Page<AuditEventEntity> result;
        if (viewer != null && viewer.getRole().getName() == RoleName.ADMIN) {
            result = repository.searchAll(eventType, cleanOutcome, cleanActor, pageable);
        } else if (viewer != null && viewer.getRole().getName() == RoleName.TEAM_LEAD) {
            result = repository.searchByOrganization(viewer.getOrganizationId(), eventType, cleanOutcome, cleanActor, pageable);
        } else {
            result = repository.searchForUser(viewerUsername, eventType, cleanOutcome, pageable);
        }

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

    public String exportCsv(String viewerUsername, AuditEventType eventType, String outcome, String actorFilter) {
        List<AuditEvent> events = search(viewerUsername, 0, MAX_PAGE_SIZE, eventType, outcome, actorFilter);
        UserEntity viewer = userRepository.findByUsernameIgnoreCase(viewerUsername).orElse(null);
        record(
                AuditEventType.AUDIT_EXPORTED,
                "SUCCESS",
                viewerUsername,
                "audit_csv",
                "Denetim kayitlari CSV olarak disa aktarildi (" + events.size() + " satir).",
                Map.of("exportedRows", events.size()),
                viewer != null ? viewer.getOrganizationId() : null
        );

        StringBuilder csv = new StringBuilder("id,timestamp,eventType,outcome,actor,target,summary\n");
        for (AuditEvent ev : events) {
            csv.append(escapeCsv(ev.id())).append(',')
                    .append(escapeCsv(ev.timestamp().toString())).append(',')
                    .append(escapeCsv(ev.eventType().name())).append(',')
                    .append(escapeCsv(ev.outcome())).append(',')
                    .append(escapeCsv(ev.actorUsername())).append(',')
                    .append(escapeCsv(ev.targetUsername() == null ? "" : ev.targetUsername())).append(',')
                    .append(escapeCsv(ev.summary())).append('\n');
        }
        return csv.toString();
    }

    @Transactional
    public void clear() {
        repository.deleteAll();
    }

    private static String escapeCsv(String raw) {
        if (raw == null) return "\"\"";
        // Neutralize CSV formula injection (=, +, -, @)
        String safe = raw;
        if (!safe.isEmpty() && ("=+-@".indexOf(safe.charAt(0)) >= 0)) {
            safe = "'" + safe;
        }
        return "\"" + safe.replace("\"", "\"\"") + "\"";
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
