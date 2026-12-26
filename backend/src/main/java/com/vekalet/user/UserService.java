package com.vekalet.user;

import com.vekalet.audit.AuditEventType;
import com.vekalet.audit.AuditService;
import com.vekalet.config.EmailNotificationService;
import com.vekalet.config.JwtService;
import com.vekalet.config.TotpService;
import com.vekalet.delegation.store.DelegationEntity;
import com.vekalet.delegation.store.DelegationJpaRepository;
import com.vekalet.organization.OrganizationEntity;
import com.vekalet.organization.OrganizationRepository;
import com.vekalet.organization.OrganizationService;
import com.vekalet.organization.TeamEntity;
import com.vekalet.organization.TeamRepository;
import com.vekalet.outbox.OutboxService;
import com.vekalet.user.UserDtos.AdminProvisionUserRequest;
import com.vekalet.user.UserDtos.AuthResponse;
import com.vekalet.user.UserDtos.ChangePasswordRequest;
import com.vekalet.user.UserDtos.LoginRequest;
import com.vekalet.user.UserDtos.MfaSetupResponse;
import com.vekalet.user.UserDtos.RegisterRequest;
import com.vekalet.user.UserDtos.UserSummary;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.OptionalLong;
import java.util.UUID;

@Service
public class UserService {

    private static final DateTimeFormatter ISO = DateTimeFormatter.ISO_LOCAL_DATE_TIME;

    private final SecureRandom secureRandom = new SecureRandom();
    private final UserRepository userRepository;
    private final RoleRepository roleRepository;
    private final OrganizationService organizationService;
    private final OrganizationRepository organizationRepository;
    private final TeamRepository teamRepository;
    private final DelegationJpaRepository delegationJpaRepository;
    private final RefreshTokenRepository refreshTokenRepository;
    private final PasswordResetTokenRepository passwordResetTokenRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;
    private final TotpService totpService;
    private final EmailNotificationService emailNotificationService;
    private final OutboxService outboxService;
    private final AuditService auditService;
    private final MeterRegistry meterRegistry;
    private final Clock clock;
    private final long refreshExpirationDays;
    private final int maxLoginFailures;
    private final long lockoutMinutes;

    public UserService(
            UserRepository userRepository,
            RoleRepository roleRepository,
            OrganizationService organizationService,
            OrganizationRepository organizationRepository,
            TeamRepository teamRepository,
            DelegationJpaRepository delegationJpaRepository,
            RefreshTokenRepository refreshTokenRepository,
            PasswordResetTokenRepository passwordResetTokenRepository,
            PasswordEncoder passwordEncoder,
            JwtService jwtService,
            TotpService totpService,
            EmailNotificationService emailNotificationService,
            OutboxService outboxService,
            AuditService auditService,
            MeterRegistry meterRegistry,
            Clock clock,
            @Value("${app.jwt.refresh-expiration-days:7}") long refreshExpirationDays,
            @Value("${app.security.lockout.max-failures:5}") int maxLoginFailures,
            @Value("${app.security.lockout.duration-minutes:15}") long lockoutMinutes
    ) {
        this.userRepository = userRepository;
        this.roleRepository = roleRepository;
        this.organizationService = organizationService;
        this.organizationRepository = organizationRepository;
        this.teamRepository = teamRepository;
        this.delegationJpaRepository = delegationJpaRepository;
        this.refreshTokenRepository = refreshTokenRepository;
        this.passwordResetTokenRepository = passwordResetTokenRepository;
        this.passwordEncoder = passwordEncoder;
        this.jwtService = jwtService;
        this.totpService = totpService;
        this.emailNotificationService = emailNotificationService;
        this.outboxService = outboxService;
        this.auditService = auditService;
        this.meterRegistry = meterRegistry;
        this.clock = clock;
        this.refreshExpirationDays = refreshExpirationDays;
        this.maxLoginFailures = maxLoginFailures;
        this.lockoutMinutes = lockoutMinutes;
    }

    @Transactional
    public AuthResponse register(RegisterRequest request) {
        UserEntity saved = createAccountWithRole(
                request.username(),
                request.firstName(),
                request.lastName(),
                request.email(),
                request.password(),
                RoleName.USER
        );

        auditService.record(
                AuditEventType.USER_REGISTERED,
                "SUCCESS",
                saved.getUsername(),
                saved.getUsername(),
                "Yeni kullanici USER roluyle kaydedildi ve Neo4j projection outbox'a eklendi.",
                Map.of("userId", saved.getId(), "role", saved.getRole().getName().name()),
                saved.getOrganizationId()
        );

        String accessToken = jwtService.generateToken(saved);
        String refreshToken = issueRefreshToken(saved.getId(), UUID.randomUUID().toString());
        return AuthResponse.bearer(accessToken, refreshToken, UserSummary.from(saved));
    }

    @Transactional
    public UserEntity createAccountWithRole(
            String rawUsername,
            String firstName,
            String lastName,
            String rawEmail,
            String rawPassword,
            RoleName assignedRole
    ) {
        OrganizationEntity defaultOrg = organizationService.getOrCreateDefaultOrganization();
        TeamEntity defaultTeam = organizationService.getOrCreateDefaultTeam(defaultOrg.getId());
        return createAccountInOrganization(
                rawUsername, firstName, lastName, rawEmail, rawPassword, assignedRole,
                defaultOrg.getId(), defaultTeam.getId()
        );
    }

    @Transactional
    public UserEntity createAccountInOrganization(
            String rawUsername,
            String firstName,
            String lastName,
            String rawEmail,
            String rawPassword,
            RoleName assignedRole,
            Long organizationId,
            Long teamId
    ) {
        String normalizedUsername = rawUsername.trim().toLowerCase();
        String normalizedEmail = rawEmail.trim().toLowerCase();

        if (userRepository.existsByUsernameIgnoreCase(normalizedUsername)
                || userRepository.existsByEmailIgnoreCase(normalizedEmail)) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT, "Bu kullanici adi veya e-posta adresi zaten kullaniliyor.");
        }

        RoleEntity role = roleRepository.findByName(assignedRole)
                .orElseGet(() -> roleRepository.save(new RoleEntity(assignedRole, assignedRole.displayName())));

        UserEntity saved = userRepository.save(new UserEntity(
                normalizedUsername,
                firstName.trim(),
                lastName.trim(),
                normalizedEmail,
                passwordEncoder.encode(rawPassword),
                role,
                organizationId,
                teamId,
                LocalDateTime.now(clock)
        ));

        outboxService.enqueue(
                "USER",
                String.valueOf(saved.getId()),
                OutboxService.EVENT_USER_UPSERTED,
                Map.of(
                        "userId", saved.getId(),
                        "username", saved.getUsername(),
                        "fullName", saved.getFullName(),
                        "role", saved.getRole().getName().name()
                )
        );
        return saved;
    }

    @Transactional(noRollbackFor = {BadCredentialsException.class, ResponseStatusException.class})
    public AuthResponse login(LoginRequest request) {
        String username = request.username().trim();
        LocalDateTime now = LocalDateTime.now(clock);
        UserEntity user = userRepository.findByUsernameIgnoreCase(username).orElse(null);

        if (user == null || !user.isEnabled()) {
            meterRegistry.counter("vekalet.auth.login.failure", "reason", "invalid_or_disabled").increment();
            auditService.record(
                    AuditEventType.USER_LOGIN,
                    "FAILURE",
                    username,
                    username,
                    "Basarisiz giris denemesi",
                    Map.of("reason", "INVALID_CREDENTIALS_OR_DISABLED"),
                    user != null ? user.getOrganizationId() : null
            );
            throw new BadCredentialsException("Kullanici adi veya sifre hatali.");
        }

        if (user.isLocked(now)) {
            meterRegistry.counter("vekalet.auth.login.failure", "reason", "locked").increment();
            auditService.record(
                    AuditEventType.USER_LOGIN,
                    "LOCKED",
                    user.getUsername(),
                    user.getUsername(),
                    "Kilitli hesaba giris denemesi reddedildi.",
                    Map.of("reason", "ACCOUNT_LOCKED"),
                    user.getOrganizationId()
            );
            throw new BadCredentialsException("Kullanici adi veya sifre hatali.");
        }

        if (!passwordEncoder.matches(request.password(), user.getPasswordHash())) {
            user.recordFailedLogin(now, maxLoginFailures, lockoutMinutes);
            userRepository.save(user);
            meterRegistry.counter("vekalet.auth.login.failure", "reason", "bad_password").increment();
            auditService.record(
                    AuditEventType.USER_LOGIN,
                    "FAILURE",
                    user.getUsername(),
                    user.getUsername(),
                    "Hatali parola girisi (deneme: " + user.getFailedLoginAttempts() + ")",
                    Map.of("failedAttempts", user.getFailedLoginAttempts(), "locked", user.isLocked(now)),
                    user.getOrganizationId()
            );
            throw new BadCredentialsException("Kullanici adi veya sifre hatali.");
        }

        if (user.isMfaEnabled()) {
            boolean mfaOk = verifyMfaOrRecovery(user, request.totpCode());
            if (!mfaOk) {
                user.recordFailedLogin(now, maxLoginFailures, lockoutMinutes);
                userRepository.save(user);
                meterRegistry.counter("vekalet.auth.login.failure", "reason", "mfa_failed").increment();
                auditService.record(
                        AuditEventType.USER_LOGIN,
                        "MFA_REQUIRED_OR_INVALID",
                        user.getUsername(),
                        user.getUsername(),
                        "MFA dogrulamasi basarisiz veya kod eksik.",
                        Map.of("mfaEnabled", true),
                        user.getOrganizationId()
                );
                throw new ResponseStatusException(
                        HttpStatus.UNAUTHORIZED,
                        "MFA dogrulama kodu (TOTP veya kurtarma kodu) gereklidir veya gecersizdir."
                );
            }
        }

        user.resetFailedLogins();
        userRepository.save(user);

        meterRegistry.counter("vekalet.auth.login.success").increment();
        auditService.record(
                AuditEventType.USER_LOGIN,
                "SUCCESS",
                user.getUsername(),
                user.getUsername(),
                "Kullanici basariyla giris yapti.",
                Map.of("userId", user.getId(), "role", user.getRole().getName().name(), "mfaUsed", user.isMfaEnabled()),
                user.getOrganizationId()
        );

        String accessToken = jwtService.generateToken(user);
        String refreshToken = issueRefreshToken(user.getId(), UUID.randomUUID().toString());
        return AuthResponse.bearer(accessToken, refreshToken, UserSummary.from(user));
    }

    @Transactional
    public UserSummary adminProvisionUser(String adminUsername, AdminProvisionUserRequest request) {
        UserEntity admin = findEntityByUsername(adminUsername);
        Long targetOrgId = request.organizationId() != null
                ? request.organizationId()
                : organizationService.getOrCreateDefaultOrganization().getId();
        organizationRepository.findById(targetOrgId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Organizasyon bulunamadi."));
        Long targetTeamId = request.teamId();
        if (targetTeamId != null) {
            TeamEntity team = teamRepository.findById(targetTeamId)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Ekip bulunamadi."));
            if (!team.getOrganizationId().equals(targetOrgId)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Secilen ekip bu organizasyona ait degil.");
            }
        } else {
            targetTeamId = organizationService.getOrCreateDefaultTeam(targetOrgId).getId();
        }

        UserEntity created = createAccountInOrganization(
                request.username(),
                request.firstName(),
                request.lastName(),
                request.email(),
                request.password(),
                request.role(),
                targetOrgId,
                targetTeamId
        );

        auditService.record(
                AuditEventType.USER_REGISTERED,
                "PROVISIONED_BY_ADMIN",
                admin.getUsername(),
                created.getUsername(),
                "Yonetici tarafindan kullanici olusturuldu (" + created.getRole().getName() + ").",
                Map.of("userId", created.getId(), "role", created.getRole().getName().name(), "organizationId", targetOrgId),
                targetOrgId
        );
        return UserSummary.from(created);
    }

    /**
     * Rotates refresh tokens under PESSIMISTIC_WRITE row lock + @Version optimistic guard.
     * Only tokens revoked via rotation (replacedById != null) trigger family-wide reuse revocation;
     * tokens revoked by explicit logout or password change simply fail with 401 without killing newer sessions.
     */
    @Transactional(noRollbackFor = {BadCredentialsException.class, ResponseStatusException.class})
    public AuthResponse refreshAccessToken(String rawRefreshToken) {
        String hash = totpService.hashSecretToken(rawRefreshToken);
        Instant now = Instant.now(clock);
        RefreshTokenEntity stored = refreshTokenRepository.findByTokenHashForUpdate(hash)
                .orElseThrow(() -> new BadCredentialsException("Gecersiz yenileme tokeni."));

        UserEntity user = userRepository.findById(stored.getUserId())
                .filter(UserEntity::isEnabled)
                .orElseThrow(() -> new BadCredentialsException("Hesap aktif degil."));

        if (stored.isRevoked()) {
            if (stored.getReplacedById() != null) {
                // Rotation replay / theft detected: revoke entire family and invalidate all access tokens
                for (RefreshTokenEntity familyMember : refreshTokenRepository.findByFamilyId(stored.getFamilyId())) {
                    familyMember.revoke(now);
                    refreshTokenRepository.save(familyMember);
                }
                user.bumpAuthzVersion();
                userRepository.save(user);
                auditService.record(
                        AuditEventType.TOKEN_REUSE_DETECTED,
                        "REVOKED_FAMILY",
                        user.getUsername(),
                        user.getUsername(),
                        "Rotasyonla degistirilmis refresh token tekrar denendi; tum oturum ailesi iptal edildi.",
                        Map.of("familyId", stored.getFamilyId()),
                        user.getOrganizationId()
                );
                throw new BadCredentialsException("Guvenlik ihlali algilandi; oturumunuz sonlandirildi.");
            }
            // Revoked due to explicit logout / password change / force-logout: reject without killing newer logins
            throw new BadCredentialsException("Bu yenileme tokeni daha once iptal edilmis.");
        }

        if (stored.getExpiresAt().isBefore(now)) {
            stored.revoke(now);
            refreshTokenRepository.save(stored);
            throw new BadCredentialsException("Yenileme tokeninin suresi dolmus.");
        }

        String newRawRefresh = generateOpaqueToken();
        String newId = UUID.randomUUID().toString();
        stored.markRotated(now, newId);
        refreshTokenRepository.save(stored);
        refreshTokenRepository.save(new RefreshTokenEntity(
                newId,
                totpService.hashSecretToken(newRawRefresh),
                stored.getFamilyId(),
                user.getId(),
                now.plus(refreshExpirationDays, ChronoUnit.DAYS),
                now
        ));

        String newAccessToken = jwtService.generateToken(user);
        return AuthResponse.bearer(newAccessToken, newRawRefresh, UserSummary.from(user));
    }

    @Transactional
    public void changePassword(String username, ChangePasswordRequest request) {
        UserEntity user = findEntityByUsername(username);
        if (!passwordEncoder.matches(request.currentPassword(), user.getPasswordHash())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Mevcut sifre hatali.");
        }
        user.changePasswordHash(passwordEncoder.encode(request.newPassword()));
        userRepository.save(user);
        revokeAllRefreshTokensForUser(user.getId());

        auditService.record(
                AuditEventType.PASSWORD_CHANGED,
                "SUCCESS",
                user.getUsername(),
                user.getUsername(),
                "Kullanici sifresi degistirildi ve onceki oturumlar sonlandirildi.",
                Map.of("userId", user.getId()),
                user.getOrganizationId()
        );
    }

    /**
     * Invalidates any previous unused reset tokens for the user, generates a new single-use
     * 30-minute SHA-256 hashed reset token, and returns it (caller must never expose it via public HTTP).
     */
    @Transactional
    public String createPasswordResetTokenForEmail(String email) {
        UserEntity user = userRepository.findByEmailIgnoreCase(email.trim()).orElse(null);
        if (user == null || !user.isEnabled()) {
            return null;
        }
        Instant now = Instant.now(clock);
        // Invalidate previous unused password reset tokens for this account
        for (PasswordResetTokenEntity oldToken : passwordResetTokenRepository.findByUserIdAndUsedAtIsNull(user.getId())) {
            oldToken.markUsed(now);
            passwordResetTokenRepository.save(oldToken);
        }
        String rawToken = generateOpaqueToken();
        passwordResetTokenRepository.save(new PasswordResetTokenEntity(
                UUID.randomUUID().toString(),
                totpService.hashSecretToken(rawToken),
                user.getId(),
                now.plus(30, ChronoUnit.MINUTES),
                now
        ));
        auditService.record(
                AuditEventType.PASSWORD_RESET_REQUESTED,
                "SUCCESS",
                user.getUsername(),
                user.getUsername(),
                "Sifre sifirlama talebi olusturuldu.",
                Map.of("userId", user.getId()),
                user.getOrganizationId()
        );
        return rawToken;
    }

    /**
     * Creates a password reset token in a short committed DB transaction, then dispatches
     * the reset email asynchronously OUTSIDE any DB transaction (no DB connection held during
     * SMTP I/O, and uniform HTTP 202 response prevents account enumeration).
     */
    public void requestAndEmailPasswordReset(String email) {
        UserEntity user = userRepository.findByEmailIgnoreCase(email.trim()).orElse(null);
        if (user == null || !user.isEnabled()) {
            return; // Generic response prevents account enumeration
        }
        String rawToken = createPasswordResetTokenForEmail(email);
        if (rawToken != null) {
            emailNotificationService.sendPasswordResetEmailAsync(user.getEmail(), user.getUsername(), rawToken);
        }
    }

    @Transactional
    public void confirmPasswordReset(String rawToken, String newPassword) {
        Instant now = Instant.now(clock);
        PasswordResetTokenEntity entity = passwordResetTokenRepository
                .findByTokenHash(totpService.hashSecretToken(rawToken))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "Sifre sifirlama baglantisi gecersiz."));

        if (entity.isUsed() || entity.getExpiresAt().isBefore(now)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Sifre sifirlama baglantisinin suresi dolmus veya kullanilmis.");
        }

        UserEntity user = userRepository.findById(entity.getUserId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Kullanici bulunamadi."));

        entity.markUsed(now);
        passwordResetTokenRepository.save(entity);

        user.changePasswordHash(passwordEncoder.encode(newPassword));
        userRepository.save(user);
        revokeAllRefreshTokensForUser(user.getId());

        auditService.record(
                AuditEventType.PASSWORD_CHANGED,
                "SUCCESS",
                user.getUsername(),
                user.getUsername(),
                "Sifre sifirlama tamamlandi ve eski oturumlar sonlandirildi.",
                Map.of("userId", user.getId(), "via", "RESET_TOKEN"),
                user.getOrganizationId()
        );
    }

    @Transactional
    public MfaSetupResponse setupMfa(String username) {
        UserEntity user = findEntityByUsername(username);
        if (user.isMfaEnabled()) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "MFA zaten aktif. Yeniden kurulum yapmak icin once parola ve mevcut TOTP koduyla MFA'yi kapatmalisiniz."
            );
        }
        String rawSecret = totpService.generateSecret();
        List<String> recoveryCodes = totpService.generateRecoveryCodes(8);
        String encryptedSecret = totpService.encryptSecret(rawSecret);
        String bcryptHashes = recoveryCodes.stream()
                .map(code -> passwordEncoder.encode(code.trim().toUpperCase(Locale.ROOT)))
                .reduce((a, b) -> a + "\n" + b)
                .orElse("");

        user.stageMfaSecret(encryptedSecret, bcryptHashes);
        userRepository.save(user);

        // NEVER log secret or recovery codes
        return new MfaSetupResponse(rawSecret, totpService.buildOtpAuthUri(user.getUsername(), rawSecret), recoveryCodes);
    }

    @Transactional
    public UserSummary enableMfa(String username, String totpCode) {
        UserEntity user = findEntityByUsername(username);
        if (user.isMfaEnabled()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "MFA zaten aktif.");
        }
        String pendingEncrypted = user.getMfaPendingSecret();
        if (pendingEncrypted == null || pendingEncrypted.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Once MFA kurulumunu (/mfa/setup) baslatmalisiniz.");
        }
        String plainSecret = totpService.decryptSecret(pendingEncrypted);
        OptionalLong matchedStep = totpService.verifyCodeAndGetStep(plainSecret, totpCode, null);
        if (matchedStep.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Gecersiz TOTP dogrulama kodu.");
        }
        user.enableMfa(matchedStep.getAsLong());
        UserEntity saved = userRepository.save(user);
        auditService.record(
                AuditEventType.MFA_CHANGED,
                "ENABLED",
                saved.getUsername(),
                saved.getUsername(),
                "TOTP cok faktorlu kimlik dogrulama (MFA) aktif edildi.",
                Map.of("userId", saved.getId()),
                saved.getOrganizationId()
        );
        return UserSummary.from(saved);
    }

    @Transactional
    public UserSummary disableMfa(String username, String password, String totpCode) {
        UserEntity user = findEntityByUsername(username);
        if (!passwordEncoder.matches(password, user.getPasswordHash())
                || !verifyMfaOrRecovery(user, totpCode)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Parola veya MFA kodu hatali.");
        }
        user.disableMfa();
        UserEntity saved = userRepository.save(user);
        revokeAllRefreshTokensForUser(saved.getId());
        auditService.record(
                AuditEventType.MFA_CHANGED,
                "DISABLED",
                saved.getUsername(),
                saved.getUsername(),
                "MFA devre disi birakildi.",
                Map.of("userId", saved.getId()),
                saved.getOrganizationId()
        );
        return UserSummary.from(saved);
    }

    @Transactional
    public UserSummary adminResetMfa(String adminUsername, Long targetUserId) {
        UserEntity admin = findEntityByUsername(adminUsername);
        UserEntity target = userRepository.findById(targetUserId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Kullanici bulunamadi."));
        target.disableMfa();
        UserEntity saved = userRepository.save(target);
        revokeAllRefreshTokensForUser(saved.getId());
        auditService.record(
                AuditEventType.MFA_CHANGED,
                "RESET_BY_ADMIN",
                admin.getUsername(),
                saved.getUsername(),
                "Yonetici tarafindan MFA sifirlandi ve oturumlar kapatildi.",
                Map.of("targetUserId", saved.getId()),
                saved.getOrganizationId()
        );
        return UserSummary.from(saved);
    }

    @Transactional
    public UserSummary changeUserRole(String adminUsername, Long targetUserId, RoleName newRole, String reason) {
        UserEntity admin = findEntityByUsername(adminUsername);
        if (admin.getId().equals(targetUserId)) {
            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN, "Yonetici kendi rolunu degistiremez (Separation of Duties).");
        }
        UserEntity target = userRepository.findById(targetUserId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Kullanici bulunamadi."));

        RoleName oldRole = target.getRole().getName();
        RoleEntity roleEntity = roleRepository.findByName(newRole)
                .orElseGet(() -> roleRepository.save(new RoleEntity(newRole, newRole.displayName())));

        target.changeRole(roleEntity);
        UserEntity updated = userRepository.save(target);
        revokeAllRefreshTokensForUser(updated.getId());
        revokeInvalidatedDelegations(updated, admin.getUsername(), "Kullanici rolu degistirildi: " + oldRole + " -> " + newRole, false);

        outboxService.enqueue(
                "USER",
                String.valueOf(updated.getId()),
                OutboxService.EVENT_USER_UPSERTED,
                Map.of(
                        "userId", updated.getId(),
                        "username", updated.getUsername(),
                        "fullName", updated.getFullName(),
                        "role", updated.getRole().getName().name()
                )
        );

        auditService.record(
                AuditEventType.USER_ROLE_CHANGED,
                "SUCCESS",
                admin.getUsername(),
                updated.getUsername(),
                "Kullanici rolu degistirildi: %s -> %s (eski JWT'ler gecersiz kilindi)."
                        .formatted(oldRole, newRole),
                Map.of(
                        "targetUserId", updated.getId(),
                        "previousRole", oldRole.name(),
                        "newRole", newRole.name(),
                        "newAuthzVersion", updated.getAuthzVersion(),
                        "reason", reason == null ? "" : reason.trim()
                ),
                updated.getOrganizationId()
        );
        return UserSummary.from(updated);
    }

    @Transactional
    public UserSummary changeUserOrganization(String adminUsername, Long targetUserId, Long organizationId, Long teamId) {
        UserEntity admin = findEntityByUsername(adminUsername);
        UserEntity target = userRepository.findById(targetUserId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Kullanici bulunamadi."));
        organizationRepository.findById(organizationId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Organizasyon bulunamadi."));
        if (teamId != null) {
            TeamEntity team = teamRepository.findById(teamId)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Ekip bulunamadi."));
            if (!team.getOrganizationId().equals(organizationId)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Secilen ekip bu organizasyona ait degil.");
            }
        }
        Long previousOrgId = target.getOrganizationId();
        target.changeOrganization(organizationId, teamId);
        UserEntity updated = userRepository.save(target);
        revokeAllRefreshTokensForUser(updated.getId());
        if (!previousOrgId.equals(organizationId)) {
            revokeInvalidatedDelegations(updated, admin.getUsername(), "Kullanici organizasyonu degistirildi", true);
        }

        auditService.record(
                AuditEventType.ORGANIZATION_UPDATED,
                "USER_REASSIGNED",
                admin.getUsername(),
                updated.getUsername(),
                "Kullanici organizasyon degisikligi: org#" + previousOrgId + " -> org#" + organizationId,
                Map.of("targetUserId", updated.getId(), "previousOrgId", previousOrgId, "newOrgId", organizationId),
                organizationId
        );
        return UserSummary.from(updated);
    }

    @Transactional
    public UserSummary changeUserStatus(String adminUsername, Long targetUserId, boolean enabled, String reason) {
        UserEntity admin = findEntityByUsername(adminUsername);
        if (admin.getId().equals(targetUserId)) {
            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN, "Yonetici kendi hesabini devre disi birakamaz.");
        }
        UserEntity target = userRepository.findById(targetUserId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Kullanici bulunamadi."));

        target.setEnabled(enabled);
        UserEntity updated = userRepository.save(target);
        if (!enabled) {
            revokeAllRefreshTokensForUser(updated.getId());
            revokeInvalidatedDelegations(updated, admin.getUsername(), "Kullanici hesabi devre disi birakildi", true);
        }

        auditService.record(
                AuditEventType.USER_STATUS_CHANGED,
                "SUCCESS",
                admin.getUsername(),
                updated.getUsername(),
                enabled ? "Kullanici hesabi aktif edildi." : "Kullanici hesabi devre disi birakildi ve oturumlari sonlandirildi.",
                Map.of(
                        "targetUserId", updated.getId(),
                        "enabled", enabled,
                        "newAuthzVersion", updated.getAuthzVersion(),
                        "reason", reason == null ? "" : reason.trim()
                ),
                updated.getOrganizationId()
        );
        return UserSummary.from(updated);
    }

    @Transactional
    public UserSummary forceLogout(String adminUsername, Long targetUserId) {
        UserEntity admin = findEntityByUsername(adminUsername);
        UserEntity target = userRepository.findById(targetUserId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Kullanici bulunamadi."));

        target.bumpAuthzVersion();
        UserEntity updated = userRepository.save(target);
        revokeAllRefreshTokensForUser(updated.getId());

        auditService.record(
                AuditEventType.FORCE_LOGOUT,
                "SUCCESS",
                admin.getUsername(),
                updated.getUsername(),
                "Kullanicinin tum aktif JWT ve refresh oturumlari sonlandirildi.",
                Map.of("targetUserId", updated.getId(), "newAuthzVersion", updated.getAuthzVersion()),
                updated.getOrganizationId()
        );
        return UserSummary.from(updated);
    }

    @Transactional
    public void revokeAllRefreshTokensForUser(Long userId) {
        Instant now = Instant.now(clock);
        for (RefreshTokenEntity token : refreshTokenRepository.findByUserId(userId)) {
            if (!token.isRevoked()) {
                token.revoke(now);
                refreshTokenRepository.save(token);
            }
        }
    }

    public UserSummary getByUsername(String username) {
        return UserSummary.from(findEntityByUsername(username));
    }

    public UserSummary getByIdForViewer(Long id, String viewerUsername) {
        UserEntity viewer = findEntityByUsername(viewerUsername);
        UserEntity target = userRepository.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Kullanici bulunamadi."));

        boolean allowed = viewer.getRole().getName() == RoleName.ADMIN
                || target.getId().equals(viewer.getId())
                || (viewer.getRole().getName() == RoleName.TEAM_LEAD
                && viewer.getOrganizationId().equals(target.getOrganizationId()));
        if (!allowed) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Baska bir kullanicinin profiline erisemezsiniz.");
        }
        return UserSummary.from(target);
    }

    public List<UserSummary> listForViewer(String viewerUsername) {
        UserEntity viewer = findEntityByUsername(viewerUsername);
        return switch (viewer.getRole().getName()) {
            case ADMIN -> userRepository.findAllByOrderByIdAsc().stream().map(UserSummary::from).toList();
            case TEAM_LEAD -> userRepository.findByOrganizationIdOrderByIdAsc(viewer.getOrganizationId())
                    .stream().map(UserSummary::from).toList();
            case PO, USER -> List.of(UserSummary.from(viewer));
        };
    }

    private void revokeInvalidatedDelegations(UserEntity user, String actorUsername, String reason, boolean forceAll) {
        LocalDateTime nowUtc = LocalDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);
        RoleName currentRole = user.getRole().getName();
        // Only revoke active/scheduled delegations whose endDate is still in the future (preserve expired history!)
        for (DelegationEntity d : delegationJpaRepository.findActiveInvolvingUser(user.getId(), nowUtc)) {
            boolean grantorInvalid = d.getGrantorId().equals(user.getId()) && (forceAll || currentRole != RoleName.TEAM_LEAD);
            boolean delegateInvalid = d.getDelegateId().equals(user.getId()) && (forceAll || currentRole != RoleName.PO);
            if (!grantorInvalid && !delegateInvalid) {
                continue;
            }
            d.revoke(nowUtc, reason);
            delegationJpaRepository.save(d);
            if ("APPROVED".equalsIgnoreCase(d.getApprovalStatus())) {
                outboxService.enqueue(
                        "DELEGATION",
                        d.getId(),
                        OutboxService.EVENT_DELEGATION_REVOKED,
                        Map.of(
                                "delegationId", d.getId(),
                                "revokedAt", ISO.format(nowUtc),
                                "revokeReason", reason
                        )
                );
            }
            auditService.record(
                    AuditEventType.DELEGATION_REVOKED,
                    "AUTO_REVOKED",
                    actorUsername,
                    user.getUsername(),
                    "Kullanici degisikligi nedeniyle vekalet otomatik iptal edildi: " + d.getId(),
                    Map.of("delegationId", d.getId(), "reason", reason),
                    d.getOrganizationId()
            );
        }
    }

    private boolean verifyMfaOrRecovery(UserEntity user, String candidate) {
        if (candidate == null || candidate.isBlank()) {
            return false;
        }
        String plainSecret = totpService.decryptSecret(user.getMfaSecret());
        OptionalLong matchedStep = totpService.verifyCodeAndGetStep(plainSecret, candidate, user.getMfaLastTotpStep());
        if (matchedStep.isPresent()) {
            user.recordTotpStepUsed(matchedStep.getAsLong());
            return true;
        }
        String hashesStored = user.getMfaRecoveryHashes();
        if (hashesStored == null || hashesStored.isBlank()) {
            return false;
        }
        String normalizedCandidate = candidate.trim().toUpperCase(Locale.ROOT);
        String delimiter = hashesStored.contains("\n") ? "\n" : ",";
        List<String> remaining = new ArrayList<>(Arrays.asList(hashesStored.split(delimiter)));
        for (int i = 0; i < remaining.size(); i++) {
            String storedHash = remaining.get(i).trim();
            if (storedHash.isEmpty()) {
                continue;
            }
            boolean matched = storedHash.startsWith("$2")
                    ? passwordEncoder.matches(normalizedCandidate, storedHash)
                    : storedHash.equals(totpService.hashSecretToken(candidate));
            if (matched) {
                remaining.remove(i);
                user.updateRecoveryHashes(String.join("\n", remaining));
                return true;
            }
        }
        return false;
    }

    private String issueRefreshToken(Long userId, String familyId) {
        String raw = generateOpaqueToken();
        Instant now = Instant.now(clock);
        refreshTokenRepository.save(new RefreshTokenEntity(
                UUID.randomUUID().toString(),
                totpService.hashSecretToken(raw),
                familyId,
                userId,
                now.plus(refreshExpirationDays, ChronoUnit.DAYS),
                now
        ));
        return raw;
    }

    private String generateOpaqueToken() {
        byte[] bytes = new byte[32];
        secureRandom.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private UserEntity findEntityByUsername(String username) {
        return userRepository.findByUsernameIgnoreCase(username)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Kullanici bulunamadi."));
    }
}
