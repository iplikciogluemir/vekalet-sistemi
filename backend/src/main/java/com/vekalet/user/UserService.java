package com.vekalet.user;

import com.vekalet.audit.AuditEventType;
import com.vekalet.audit.AuditService;
import com.vekalet.config.JwtService;
import com.vekalet.delegation.DelegationGraphGateway;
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

import java.util.List;
import java.util.Map;

@Service
public class UserService {

    private final UserRepository userRepository;
    private final RoleRepository roleRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;
    private final DelegationGraphGateway graphGateway;
    private final AuditService auditService;

    public UserService(
            UserRepository userRepository,
            RoleRepository roleRepository,
            PasswordEncoder passwordEncoder,
            JwtService jwtService,
            DelegationGraphGateway graphGateway,
            AuditService auditService
    ) {
        this.userRepository = userRepository;
        this.roleRepository = roleRepository;
        this.passwordEncoder = passwordEncoder;
        this.jwtService = jwtService;
        this.graphGateway = graphGateway;
        this.auditService = auditService;
    }

    @Transactional
    public AuthResponse register(RegisterRequest request) {
        String normalizedUsername = request.username().trim().toLowerCase();
        String normalizedEmail = request.email().trim().toLowerCase();

        if (userRepository.existsByUsernameIgnoreCase(normalizedUsername)
                || userRepository.existsByEmailIgnoreCase(normalizedEmail)) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT, "Bu kullanici adi veya e-posta adresi zaten kullaniliyor.");
        }

        RoleEntity role = roleRepository.findByName(request.role())
                .orElseGet(() -> roleRepository.save(new RoleEntity(request.role(), request.role().displayName())));

        UserEntity saved = userRepository.save(new UserEntity(
                normalizedUsername,
                request.firstName().trim(),
                request.lastName().trim(),
                normalizedEmail,
                passwordEncoder.encode(request.password()),
                role
        ));

        // 3. Asama: H2'deki ayni kullanici ID'si ile Neo4j'de Person dugumu olustur.
        // Neo4j yazimi basarisiz olursa @Transactional H2 kaydini geri alir (tutarlilik garantisi).
        try {
            graphGateway.upsertPerson(
                    saved.getId(),
                    saved.getUsername(),
                    saved.getFullName(),
                    saved.getRole().getName().name()
            );
        } catch (Exception ex) {
            throw new IllegalStateException(
                    "Neo4j Person dugumu olusturulamadigi icin kayit geri alindi: " + ex.getMessage(), ex);
        }

        auditService.record(
                AuditEventType.USER_REGISTERED,
                "SUCCESS",
                saved.getUsername(),
                saved.getUsername(),
                "Yeni kullanici H2 ve Neo4j Person dugumu olarak kaydedildi.",
                Map.of(
                        "userId", saved.getId(),
                        "role", saved.getRole().getName().name()
                )
        );

        String token = jwtService.generateToken(saved);
        return AuthResponse.bearer(token, UserSummary.from(saved));
    }

    public AuthResponse login(LoginRequest request) {
        String username = request.username().trim();
        UserEntity user = userRepository.findByUsernameIgnoreCase(username).orElse(null);

        if (user == null || !passwordEncoder.matches(request.password(), user.getPasswordHash())) {
            auditService.record(
                    AuditEventType.USER_LOGIN,
                    "FAILURE",
                    username,
                    username,
                    "Basarisiz giris denemesi",
                    Map.of("reason", "INVALID_CREDENTIALS")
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
        return userRepository.findByUsernameIgnoreCase(username)
                .map(UserSummary::from)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Kullanici bulunamadi."));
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
}
