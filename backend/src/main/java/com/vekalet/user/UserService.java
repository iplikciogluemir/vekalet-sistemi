package com.vekalet.user;

import com.vekalet.audit.AuditEventType;
import com.vekalet.audit.AuditService;
import com.vekalet.config.JwtService;
import com.vekalet.outbox.OutboxService;
import com.vekalet.user.UserDtos.AuthResponse;
import com.vekalet.user.UserDtos.LoginRequest;
import com.vekalet.user.UserDtos.RegisterRequest;
import com.vekalet.user.UserDtos.UserSummary;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

@Service
public class UserService {

    private final UserRepository userRepository;
    private final RoleRepository roleRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;
    private final OutboxService outboxService;
    private final AuditService auditService;
    private final Clock clock;

    public UserService(
            UserRepository userRepository,
            RoleRepository roleRepository,
            PasswordEncoder passwordEncoder,
            JwtService jwtService,
            OutboxService outboxService,
            AuditService auditService,
            Clock clock
    ) {
        this.userRepository = userRepository;
        this.roleRepository = roleRepository;
        this.passwordEncoder = passwordEncoder;
        this.jwtService = jwtService;
        this.outboxService = outboxService;
        this.auditService = auditService;
        this.clock = clock;
    }

    /**
     * Public self-registration ALWAYS assigns RoleName.USER on the server.
     * Commits authoritatively to the relational DB and enqueues an outbox event
     * in the same transaction for idempotent Neo4j Person projection.
     */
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
                Map.of(
                        "userId", saved.getId(),
                        "role", saved.getRole().getName().name()
                )
        );

        String token = jwtService.generateToken(saved);
        return AuthResponse.bearer(token, UserSummary.from(saved));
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
                )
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
                )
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

        auditService.record(
                AuditEventType.FORCE_LOGOUT,
                "SUCCESS",
                admin.getUsername(),
                updated.getUsername(),
                "Kullanicinin tum aktif JWT oturumlari sonlandirildi.",
                Map.of("targetUserId", updated.getId(), "newAuthzVersion", updated.getAuthzVersion())
        );
        return UserSummary.from(updated);
    }

    public AuthResponse login(LoginRequest request) {
        String username = request.username().trim();
        UserEntity user = userRepository.findByUsernameIgnoreCase(username).orElse(null);

        if (user == null || !user.isEnabled() || !passwordEncoder.matches(request.password(), user.getPasswordHash())) {
            auditService.record(
                    AuditEventType.USER_LOGIN,
                    "FAILURE",
                    username,
                    username,
                    "Basarisiz giris denemesi",
                    Map.of("reason", "INVALID_CREDENTIALS_OR_DISABLED")
            );
            throw new BadCredentialsException("Kullanici adi veya sifre hatali.");
        }

        auditService.record(
                AuditEventType.USER_LOGIN,
                "SUCCESS",
                user.getUsername(),
                user.getUsername(),
                "Kullanici basariyla giris yapti.",
                Map.of("userId", user.getId(), "role", user.getRole().getName().name())
        );

        String token = jwtService.generateToken(user);
        return AuthResponse.bearer(token, UserSummary.from(user));
    }

    public UserSummary getByUsername(String username) {
        return UserSummary.from(findEntityByUsername(username));
    }

    public UserSummary getByIdForViewer(Long id, String viewerUsername, boolean canViewAll) {
        UserEntity target = userRepository.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Kullanici bulunamadi."));
        if (!canViewAll && !target.getUsername().equalsIgnoreCase(viewerUsername)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Baska bir kullanicinin profiline erisemezsiniz.");
        }
        return UserSummary.from(target);
    }

    public List<UserSummary> listForViewer(String viewerUsername, boolean canViewAll) {
        if (canViewAll) {
            return userRepository.findAllByOrderByIdAsc().stream()
                    .map(UserSummary::from)
                    .toList();
        }
        return userRepository.findByUsernameIgnoreCase(viewerUsername)
                .map(UserSummary::from)
                .map(List::of)
                .orElseGet(List::of);
    }

    private UserEntity findEntityByUsername(String username) {
        return userRepository.findByUsernameIgnoreCase(username)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Kullanici bulunamadi."));
    }
}
