package com.vekalet.audit;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;

@Entity
@Table(name = "audit_events")
public class AuditEventEntity {

    @Id
    @Column(length = 36)
    private String id;

    @Column(name = "organization_id")
    private Long organizationId;

    @Enumerated(EnumType.STRING)
    @Column(name = "event_type", nullable = false, length = 48)
    private AuditEventType eventType;

    @Column(nullable = false, length = 32)
    private String outcome;

    @Column(name = "actor_username", nullable = false, length = 64)
    private String actorUsername;

    @Column(name = "target_username", length = 64)
    private String targetUsername;

    @Column(name = "trace_id", length = 64)
    private String traceId;

    @Column(name = "source_ip", length = 64)
    private String sourceIp;

    @Column(nullable = false, length = 512)
    private String summary;

    @Column(name = "details_json", nullable = false, columnDefinition = "TEXT")
    private String detailsJson;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected AuditEventEntity() {
    }

    public AuditEventEntity(
            String id,
            Long organizationId,
            AuditEventType eventType,
            String outcome,
            String actorUsername,
            String targetUsername,
            String traceId,
            String sourceIp,
            String summary,
            String detailsJson,
            Instant createdAt
    ) {
        this.id = id;
        this.organizationId = organizationId;
        this.eventType = eventType;
        this.outcome = outcome;
        this.actorUsername = actorUsername;
        this.targetUsername = targetUsername;
        this.traceId = traceId;
        this.sourceIp = sourceIp;
        this.summary = summary;
        this.detailsJson = detailsJson;
        this.createdAt = createdAt;
    }

    public String getId() {
        return id;
    }

    public Long getOrganizationId() {
        return organizationId;
    }

    public AuditEventType getEventType() {
        return eventType;
    }

    public String getOutcome() {
        return outcome;
    }

    public String getActorUsername() {
        return actorUsername;
    }

    public String getTargetUsername() {
        return targetUsername;
    }

    public String getTraceId() {
        return traceId;
    }

    public String getSourceIp() {
        return sourceIp;
    }

    public String getSummary() {
        return summary;
    }

    public String getDetailsJson() {
        return detailsJson;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
