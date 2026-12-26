package com.vekalet.user;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import java.time.LocalDateTime;

@Entity
@Table(name = "users")
public class UserEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, unique = true, length = 64)
    private String username;

    @Column(name = "first_name", nullable = false, length = 64)
    private String firstName;

    @Column(name = "last_name", nullable = false, length = 64)
    private String lastName;

    @Column(nullable = false, unique = true, length = 128)
    private String email;

    @Column(name = "password_hash", nullable = false, length = 120)
    private String passwordHash;

    @ManyToOne(fetch = FetchType.EAGER, optional = false)
    @JoinColumn(name = "role_id", nullable = false)
    private RoleEntity role;

    @Column(name = "organization_id", nullable = false)
    private Long organizationId;

    @Column(name = "team_id")
    private Long teamId;

    @Column(nullable = false)
    private boolean enabled = true;

    @Column(name = "authz_version", nullable = false)
    private long authzVersion = 1L;

    @Column(name = "failed_login_attempts", nullable = false)
    private int failedLoginAttempts = 0;

    @Column(name = "locked_until")
    private LocalDateTime lockedUntil;

    @Column(name = "mfa_enabled", nullable = false)
    private boolean mfaEnabled = false;

    @Column(name = "mfa_secret", length = 256)
    private String mfaSecret;

    @Column(name = "mfa_recovery_hashes", columnDefinition = "TEXT")
    private String mfaRecoveryHashes;

    @Column(name = "mfa_pending_secret", length = 256)
    private String mfaPendingSecret;

    @Column(name = "mfa_pending_recovery_hashes", columnDefinition = "TEXT")
    private String mfaPendingRecoveryHashes;

    @Column(name = "mfa_last_totp_step")
    private Long mfaLastTotpStep;

    @Version
    @Column(nullable = false)
    private long version = 0L;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    protected UserEntity() {
    }

    public UserEntity(
            String username,
            String firstName,
            String lastName,
            String email,
            String passwordHash,
            RoleEntity role,
            Long organizationId,
            Long teamId,
            LocalDateTime createdAt
    ) {
        this.username = username;
        this.firstName = firstName;
        this.lastName = lastName;
        this.email = email;
        this.passwordHash = passwordHash;
        this.role = role;
        this.organizationId = organizationId;
        this.teamId = teamId;
        this.enabled = true;
        this.authzVersion = 1L;
        this.failedLoginAttempts = 0;
        this.mfaEnabled = false;
        this.createdAt = createdAt;
    }

    public void changeRole(RoleEntity newRole) {
        this.role = newRole;
        this.authzVersion++;
    }

    public void changeOrganization(Long organizationId, Long teamId) {
        this.organizationId = organizationId;
        this.teamId = teamId;
        this.authzVersion++;
    }

    public void changePasswordHash(String newPasswordHash) {
        this.passwordHash = newPasswordHash;
        this.failedLoginAttempts = 0;
        this.lockedUntil = null;
        this.authzVersion++;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
        this.authzVersion++;
    }

    public void bumpAuthzVersion() {
        this.authzVersion++;
    }

    public boolean isLocked(LocalDateTime now) {
        return lockedUntil != null && lockedUntil.isAfter(now);
    }

    public void recordFailedLogin(LocalDateTime now, int maxFailures, long lockoutMinutes) {
        // Once a previous lockout period has expired, reset the counter so a single typo does not immediately re-lock
        if (this.lockedUntil != null && !this.lockedUntil.isAfter(now)) {
            this.failedLoginAttempts = 0;
            this.lockedUntil = null;
        }
        this.failedLoginAttempts++;
        if (this.failedLoginAttempts >= maxFailures) {
            this.lockedUntil = now.plusMinutes(lockoutMinutes);
        }
    }

    public void resetFailedLogins() {
        this.failedLoginAttempts = 0;
        this.lockedUntil = null;
    }

    /**
     * Stages an encrypted MFA secret and BCrypt-hashed recovery codes in pending columns
     * without touching active MFA state (prevents disabling active MFA via /mfa/setup).
     */
    public void stageMfaSecret(String encryptedSecret, String recoveryHashesSerialized) {
        this.mfaPendingSecret = encryptedSecret;
        this.mfaPendingRecoveryHashes = recoveryHashesSerialized;
    }

    public void enableMfa(long matchedTotpStep) {
        this.mfaSecret = this.mfaPendingSecret;
        this.mfaRecoveryHashes = this.mfaPendingRecoveryHashes;
        this.mfaPendingSecret = null;
        this.mfaPendingRecoveryHashes = null;
        this.mfaLastTotpStep = matchedTotpStep;
        this.mfaEnabled = true;
    }

    public void disableMfa() {
        this.mfaEnabled = false;
        this.mfaSecret = null;
        this.mfaRecoveryHashes = null;
        this.mfaPendingSecret = null;
        this.mfaPendingRecoveryHashes = null;
        this.mfaLastTotpStep = null;
        this.authzVersion++;
    }

    public void recordTotpStepUsed(long matchedTotpStep) {
        this.mfaLastTotpStep = matchedTotpStep;
    }

    public void updateRecoveryHashes(String recoveryHashesSerialized) {
        this.mfaRecoveryHashes = recoveryHashesSerialized;
    }

    public Long getId() {
        return id;
    }

    public String getUsername() {
        return username;
    }

    public String getFirstName() {
        return firstName;
    }

    public String getLastName() {
        return lastName;
    }

    public String getFullName() {
        return firstName + " " + lastName;
    }

    public String getEmail() {
        return email;
    }

    public String getPasswordHash() {
        return passwordHash;
    }

    public RoleEntity getRole() {
        return role;
    }

    public Long getOrganizationId() {
        return organizationId;
    }

    public Long getTeamId() {
        return teamId;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public long getAuthzVersion() {
        return authzVersion;
    }

    public int getFailedLoginAttempts() {
        return failedLoginAttempts;
    }

    public LocalDateTime getLockedUntil() {
        return lockedUntil;
    }

    public boolean isMfaEnabled() {
        return mfaEnabled;
    }

    public String getMfaSecret() {
        return mfaSecret;
    }

    public String getMfaRecoveryHashes() {
        return mfaRecoveryHashes;
    }

    public String getMfaPendingSecret() {
        return mfaPendingSecret;
    }

    public String getMfaPendingRecoveryHashes() {
        return mfaPendingRecoveryHashes;
    }

    public Long getMfaLastTotpStep() {
        return mfaLastTotpStep;
    }

    public long getVersion() {
        return version;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }
}
