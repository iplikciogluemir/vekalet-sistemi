package com.vekalet.user;

import com.vekalet.audit.AuditEventType;
import com.vekalet.audit.AuditService;
import com.vekalet.config.AuthRateLimiter;
import com.vekalet.config.ClientIpResolver;
import com.vekalet.config.EmailNotificationService;
import com.vekalet.config.TokenRevocationService;
import com.vekalet.user.UserDtos.AuthResponse;
import com.vekalet.user.UserDtos.ChangePasswordRequest;
import com.vekalet.user.UserDtos.LoginRequest;
import com.vekalet.user.UserDtos.MfaDisableRequest;
import com.vekalet.user.UserDtos.MfaSetupResponse;
import com.vekalet.user.UserDtos.MfaVerifyRequest;
import com.vekalet.user.UserDtos.PasswordResetConfirmRequest;
import com.vekalet.user.UserDtos.PasswordResetRequest;
import com.vekalet.user.UserDtos.RefreshRequest;
import com.vekalet.user.UserDtos.RegisterRequest;
import com.vekalet.user.UserDtos.UserSummary;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;

@RestController
@RequestMapping("/api/auth")
@Tag(name = "Kimlik Yonetimi", description = "Public USER kaydi, giris, refresh token rotasyonu, MFA (TOTP), sifre yonetimi ve kalici JWT iptali")
public class AuthController {

    private final UserService userService;
    private final AuthRateLimiter rateLimiter;
    private final ClientIpResolver clientIpResolver;
    private final TokenRevocationService tokenRevocationService;
    private final AuditService auditService;
    private final EmailNotificationService emailNotificationService;
    private final boolean publicRegistrationEnabled;

    public AuthController(
            UserService userService,
            AuthRateLimiter rateLimiter,
            ClientIpResolver clientIpResolver,
            TokenRevocationService tokenRevocationService,
            AuditService auditService,
            EmailNotificationService emailNotificationService,
            @Value("${app.auth.public-registration-enabled:true}") boolean publicRegistrationEnabled
    ) {
        this.userService = userService;
        this.rateLimiter = rateLimiter;
        this.clientIpResolver = clientIpResolver;
        this.tokenRevocationService = tokenRevocationService;
        this.auditService = auditService;
        this.emailNotificationService = emailNotificationService;
        this.publicRegistrationEnabled = publicRegistrationEnabled;
    }

    @PostMapping("/register")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Public kullanici kaydi (sabit USER rolu)")
    public AuthResponse register(@Valid @RequestBody RegisterRequest request, HttpServletRequest httpRequest) {
        if (!publicRegistrationEnabled) {
            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN,
                    "Herkese acik kayit bu ortamda kapali. Hesap olusturmak icin sistem yoneticinizle iletisime gecin."
            );
        }
        rateLimiter.checkAllowed("register", clientIpResolver.resolve(httpRequest), 10, 60);
        return userService.register(request);
    }

    @PostMapping("/login")
    @Operation(summary = "Kullanici girisi (opsiyonel TOTP MFA kodu ile)")
    public AuthResponse login(@Valid @RequestBody LoginRequest request, HttpServletRequest httpRequest) {
        String ip = clientIpResolver.resolve(httpRequest);
        String acct = request.username().trim().toLowerCase();
        rateLimiter.checkAllowed("login-ip", ip, 20, 60);
        rateLimiter.checkAllowed("login-account", acct, 20, 60);
        return userService.login(request);
    }

    @PostMapping("/refresh")
    @Operation(summary = "Refresh token rotasyonu (reuse detection korumali)")
    public AuthResponse refresh(@Valid @RequestBody RefreshRequest request, HttpServletRequest httpRequest) {
        rateLimiter.checkAllowed("refresh", clientIpResolver.resolve(httpRequest), 30, 60);
        return userService.refreshAccessToken(request.refreshToken());
    }

    @PostMapping("/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Oturumu kapat, access JWT ve refresh tokenlari iptal et")
    public void logout(Authentication authentication) {
        if (authentication != null && authentication.getPrincipal() instanceof Jwt jwt) {
            Number uid = jwt.getClaim("uid");
            Long userId = uid != null ? uid.longValue() : null;
            tokenRevocationService.revoke(jwt.getId(), userId, jwt.getExpiresAt());
            if (userId != null) {
                userService.revokeAllRefreshTokensForUser(userId);
            }
            auditService.record(
                    AuditEventType.USER_LOGOUT,
                    "SUCCESS",
                    authentication.getName(),
                    authentication.getName(),
                    "Kullanici oturumu kapatildi, JWT ve refresh tokenlar iptal edildi.",
                    Map.of("jti", jwt.getId() != null ? jwt.getId() : "none"),
                    null
            );
        }
    }

    @PostMapping("/change-password")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Sifre degistir (onceki tum oturumlari sonlandirir)")
    public void changePassword(@Valid @RequestBody ChangePasswordRequest request, Authentication auth) {
        userService.changePassword(auth.getName(), request);
    }

    @PostMapping("/password-reset/request")
    @ResponseStatus(HttpStatus.ACCEPTED)
    @Operation(summary = "Sifre sifirlama talebi (SMTP aciksa gercek e-posta gonderir, kapaliysa 503 doner)")
    public Map<String, String> requestPasswordReset(
            @Valid @RequestBody PasswordResetRequest request,
            HttpServletRequest httpRequest
    ) {
        if (!emailNotificationService.isEnabled()) {
            throw new ResponseStatusException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "E-posta gonderim servisi (SMTP) yapilandirilmadigi icin self-service sifre sifirlama kapali. Sistem yoneticinizle iletisime gecin."
            );
        }
        rateLimiter.checkAllowed("password-reset", clientIpResolver.resolve(httpRequest), 5, 60);
        userService.requestAndEmailPasswordReset(request.email());
        return Map.of("message", "Eger bu e-posta adresi kayitliysa sifre sifirlama talimatlari e-posta ile iletilmistir.");
    }

    @PostMapping("/password-reset/confirm")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Tek kullanimlik token ile sifre sifirlamayi onayla")
    public void confirmPasswordReset(
            @Valid @RequestBody PasswordResetConfirmRequest request,
            HttpServletRequest httpRequest
    ) {
        rateLimiter.checkAllowed("password-reset-confirm", clientIpResolver.resolve(httpRequest), 10, 60);
        userService.confirmPasswordReset(request.token(), request.newPassword());
    }

    @PostMapping("/mfa/setup")
    @Operation(summary = "TOTP MFA kurulumunu baslat (secret ve tek kullanimlik kurtarma kodlari uretir)")
    public MfaSetupResponse setupMfa(Authentication auth) {
        return userService.setupMfa(auth.getName());
    }

    @PostMapping("/mfa/enable")
    @Operation(summary = "TOTP kodunu dogrulayarak MFA'yi etkinlestir")
    public UserSummary enableMfa(@Valid @RequestBody MfaVerifyRequest request, Authentication auth) {
        return userService.enableMfa(auth.getName(), request.totpCode());
    }

    @PostMapping("/mfa/disable")
    @Operation(summary = "Parola ve TOTP dogrulamasiyla MFA'yi devre disi birak")
    public UserSummary disableMfa(@Valid @RequestBody MfaDisableRequest request, Authentication auth) {
        return userService.disableMfa(auth.getName(), request.password(), request.totpCode());
    }

    @GetMapping("/me")
    @Operation(summary = "Aktif kullanici bilgisi")
    public UserSummary me(Authentication authentication) {
        return userService.getByUsername(authentication.getName());
    }
}
