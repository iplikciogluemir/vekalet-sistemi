package com.vekalet.organization;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

@Entity
@Table(name = "organizations")
public class OrganizationEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, unique = true, length = 64)
    private String code;

    @Column(nullable = false, length = 128)
    private String name;

    @Column(nullable = false)
    private boolean active = true;

    @Column(name = "approval_required", nullable = false)
    private boolean approvalRequired = false;

    @Column(name = "max_delegation_days", nullable = false)
    private int maxDelegationDays = 90;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    protected OrganizationEntity() {
    }

    public OrganizationEntity(
            String code,
            String name,
            boolean approvalRequired,
            int maxDelegationDays,
            LocalDateTime createdAt
    ) {
        this.code = code;
        this.name = name;
        this.active = true;
        this.approvalRequired = approvalRequired;
        this.maxDelegationDays = maxDelegationDays;
        this.createdAt = createdAt;
    }

    public void updateSettings(Boolean active, Boolean approvalRequired, Integer maxDelegationDays) {
        if (active != null) {
            this.active = active;
        }
        if (approvalRequired != null) {
            this.approvalRequired = approvalRequired;
        }
        if (maxDelegationDays != null) {
            this.maxDelegationDays = maxDelegationDays;
        }
    }

    public Long getId() {
        return id;
    }

    public String getCode() {
        return code;
    }

    public String getName() {
        return name;
    }

    public boolean isActive() {
        return active;
    }

    public boolean isApprovalRequired() {
        return approvalRequired;
    }

    public int getMaxDelegationDays() {
        return maxDelegationDays;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }
}
