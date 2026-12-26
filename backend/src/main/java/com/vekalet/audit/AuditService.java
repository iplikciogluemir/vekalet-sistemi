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
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
public class AuditService {

    private static final Logger AUDIT_LOG = LoggerFactory.getLogger("com.vekalet.audit");
    private static final int MAX_PAGE_SIZE = 100;
    private static final int MAX_EXPORT_ROWS = 10_000;
    private static final int MAX_USERNAME_LEN = 64;
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};

    public record CsvExportResult(String csv, int rowCount, boolean truncated, int maxRows) {
    }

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

    /**
     * Participates in the caller's existing transaction (Propagation.REQUIRED) so:
     * 1) No dual DB connection is held (eliminating HikariCP pool-exhaustion deadlocks).
     * 2) Rolled-back transactions NEVER leave phantom SUCCESS audit rows or ELK logs.
     * ELK JSON log emission is deferred to TransactionSynchronization.afterCommit() when a transaction is active.
     */
    @Transactional(propagation = Propagation.REQUIRED)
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

    @Transactional(propagation = Propagation.REQUIRED)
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
        String safeActor = truncate(actorUsername, MAX_USERNAME_LEN);
        String safeTarget = targetUsername == null ? null : truncate(targetUsername, MAX_USERNAME_LEN);
        String safeSummary = truncate(summary, 500);
        String detailsJson = serializeDetails(safeDetails);

        repository.save(new AuditEventEntity(
                id,
                organizationId,
                eventType,
                truncate(outcome, 32),
                safeActor,
                safeTarget,
                truncate(traceId, 64),
                truncate(sourceIp, 64),
                safeSummary,
                detailsJson,
                now
        ));

        var event = new AuditEvent(id, eventType, outcome, safeActor, safeTarget, safeSummary, safeDetails, now);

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

        Runnable emitElk = () -> AUDIT_LOG.info(Markers.appendEntries(payload), "[{}] {} | actor={} target={} | {}",
                event.eventType(), event.outcome(), event.actorUsername(),
                event.targetUsername() == null ? "-" : event.targetUsername(), event.summary());

        if (TransactionSynchronizationManager.isSynchronizationActive()
                && TransactionSynchronizationManager.isActualTransactionActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    emitElk.run();
                }
            });
        } else {
            emitElk.run();
        }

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
        return searchPage(viewerUsername, page, size, eventType, outcome, actorFilter).getContent().stream()
                .map(this::toDto)
                .toList();
    }

    @Transactional
    public CsvExportResult exportCsvDetailed(String viewerUsername, AuditEventType eventType, String outcome, String actorFilter) {
        List<AuditEvent> allEvents = new ArrayList<>();
        int page = 0;
        boolean truncated = false;
        while (allEvents.size() < MAX_EXPORT_ROWS) {
            Page<AuditEventEntity> slice = searchPage(viewerUsername, page, MAX_PAGE_SIZE, eventType, outcome, actorFilter);
            for (AuditEventEntity entity : slice.getContent()) {
                if (allEvents.size() >= MAX_EXPORT_ROWS) {
                    truncated = true;
                    break;
                }
                allEvents.add(toDto(entity));
            }
            if (!slice.hasNext()) {
                break;
            }
            if (allEvents.size() >= MAX_EXPORT_ROWS) {
                truncated = true;
                break;
            }
            page++;
        }

        UserEntity viewer = userRepository.findByUsernameIgnoreCase(viewerUsername).orElse(null);
        record(
                AuditEventType.AUDIT_EXPORTED,
                "SUCCESS",
                viewerUsername,
                "audit_csv",
                "Denetim kayitlari CSV olarak disa aktarildi (" + allEvents.size() + " satir"
                        + (truncated ? ", limit=" + MAX_EXPORT_ROWS : "") + ").",
                Map.of("exportedRows", allEvents.size(), "truncated", truncated, "maxRows", MAX_EXPORT_ROWS),
                viewer != null ? viewer.getOrganizationId() : null
        );

        StringBuilder csv = new StringBuilder("id,timestamp,eventType,outcome,actor,target,summary\n");
        for (AuditEvent ev : allEvents) {
            csv.append(escapeCsv(ev.id())).append(',')
                    .append(escapeCsv(ev.timestamp().toString())).append(',')
                    .append(escapeCsv(ev.eventType().name())).append(',')
                    .append(escapeCsv(ev.outcome())).append(',')
                    .append(escapeCsv(ev.actorUsername())).append(',')
                    .append(escapeCsv(ev.targetUsername() == null ? "" : ev.targetUsername())).append(',')
                    .append(escapeCsv(ev.summary())).append('\n');
        }
        return new CsvExportResult(csv.toString(), allEvents.size(), truncated, MAX_EXPORT_ROWS);
    }

    @Transactional
    public String exportCsv(String viewerUsername, AuditEventType eventType, String outcome, String actorFilter) {
        return exportCsvDetailed(viewerUsername, eventType, outcome, actorFilter).csv();
    }

    @Transactional
    public void clear() {
        repository.deleteAll();
    }

    private Page<AuditEventEntity> searchPage(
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

        if (viewer != null && viewer.getRole().getName() == RoleName.ADMIN) {
            return repository.searchAll(eventType, cleanOutcome, cleanActor, pageable);
        } else if (viewer != null && viewer.getRole().getName() == RoleName.TEAM_LEAD) {
            return repository.searchByOrganization(viewer.getOrganizationId(), eventType, cleanOutcome, cleanActor, pageable);
        } else {
            return repository.searchForUser(viewerUsername, eventType, cleanOutcome, pageable);
        }
    }

    private AuditEvent toDto(AuditEventEntity e) {
        return new AuditEvent(
                e.getId(),
                e.getEventType(),
                e.getOutcome(),
                e.getActorUsername(),
                e.getTargetUsername(),
                e.getSummary(),
                deserializeDetails(e.getDetailsJson()),
                e.getCreatedAt()
        );
    }

    /**
     * Neutralizes spreadsheet formula injection including leading =, +, -, @, TAB (\t), and CR (\r).
     */
    static String escapeCsv(String raw) {
        if (raw == null) return "\"\"";
        String safe = raw;
        if (!safe.isEmpty()) {
            char first = safe.charAt(0);
            if ("=+-@\t\r".indexOf(first) >= 0) {
                safe = "'" + safe;
            }
        }
        return "\"" + safe.replace("\"", "\"\"") + "\"";
    }

    private static String truncate(String value, int maxLen) {
        if (value == null) return null;
        return value.length() <= maxLen ? value : value.substring(0, maxLen);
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
