package com.vekalet.delegation.store;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import java.time.LocalDateTime;

@Entity
@Table(name = "delegations")
public class DelegationEntity {

    @Id
    @Column(length = 36)
    private String id;

    @Column(name = "grantor_id", nullable = false)
    private Long grantorId;

    @Column(name = "delegate_id", nullable = false)
    private Long delegateId;

    @Column(name = "start_date", nullable = false)
    private LocalDateTime startDate;

    @Column(name = "end_date", nullable = false)
    private LocalDateTime endDate;

    @Column(nullable = false, length = 250)
    private String reason;

    @Column(nullable = false, length = 24)
    private String status;

    @Column(name = "revoke_reason", length = 250)
    private String revokeReason;

    @Column(name = "revoked_at")
    private LocalDateTime revokedAt;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    @Version
    @Column(nullable = false)
    private long version = 0L;

    protected DelegationEntity() {
    }

    public DelegationEntity(
            String id,
            Long grantorId,
            Long delegateId,
            LocalDateTime startDate,
            LocalDateTime endDate,
            String reason,
            LocalDateTime createdAt
    ) {
        this.id = id;
        this.grantorId = grantorId;
        this.delegateId = delegateId;
        this.startDate = startDate;
        this.endDate = endDate;
        this.reason = reason;
        this.status = "ACTIVE";
        this.createdAt = createdAt;
    }

    public void revoke(LocalDateTime revokedAt, String revokeReason) {
        this.status = "REVOKED";
        this.revokedAt = revokedAt;
        this.revokeReason = revokeReason;
    }

    public String getId() {
        return id;
    }

    public Long getGrantorId() {
        return grantorId;
    }

    public Long getDelegateId() {
        return delegateId;
    }

    public LocalDateTime getStartDate() {
        return startDate;
    }

    public LocalDateTime getEndDate() {
        return endDate;
    }

    public String getReason() {
        return reason;
    }

    public String getStatus() {
        return status;
    }

    public String getRevokeReason() {
        return revokeReason;
    }

    public LocalDateTime getRevokedAt() {
        return revokedAt;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public long getVersion() {
        return version;
    }
}
