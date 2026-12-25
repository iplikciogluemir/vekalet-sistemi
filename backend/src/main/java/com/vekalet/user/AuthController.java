package com.vekalet.user;

import com.vekalet.audit.AuditEventType;
import com.vekalet.audit.AuditService;
import com.vekalet.config.AuthRateLimiter;
import com.vekalet.config.TokenRevocationService;
import com.vekalet.user.UserDtos.AuthResponse;
import com.vekalet.user.UserDtos.LoginRequest;
import com.vekalet.user.UserDtos.RegisterRequest;
import com.vekalet.user.UserDtos.UserSummary;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RequestMapping("/api/auth")
@Tag(name = "Kimlik Yonetimi (H2)", description = "Kullanici kayit, giris, oturum iptali ve JWT islemleri")
public class AuthController {

    private final UserService userService;
    private final AuthRateLimiter rateLimiter;
    private final TokenRevocationService tokenRevocationService;
    private final AuditService auditService;

    public AuthController(
            UserService userService,
            AuthRateLimiter rateLimiter,
            TokenRevocationService tokenRevocationService,
            AuditService auditService
    ) {
        this.userService = userService;
        this.rateLimiter = rateLimiter;
        this.tokenRevocationService = tokenRevocationService;
        this.auditService = auditService;
    }

    @PostMapping("/register")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Kullanici kaydi", description = "H2 veritabanina kullanici kaydeder ve ayni ID ile Neo4j Person dugumu olusturur")
    public AuthResponse register(@Valid @RequestBody RegisterRequest request, HttpServletRequest httpRequest) {
        rateLimiter.checkAllowed("register:" + clientIp(httpRequest));
        return userService.register(request);
    }

    @PostMapping("/login")
    @Operation(summary = "Kullanici girisi", description = "BCrypt dogrulamasi sonrasi kisa omurlu JWT Bearer token uretir")
    public AuthResponse login(@Valid @RequestBody LoginRequest request, HttpServletRequest httpRequest) {
        rateLimiter.checkAllowed("login:" + clientIp(httpRequest) + ":" + request.username().trim().toLowerCase());
        return userService.login(request);
    }

    @PostMapping("/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Oturumu kapat ve tokeni iptal et", description = "Mevcut JWT'nin jti kimligini sunucu tarafinda gecersiz kilar")
    public void logout(Authentication authentication) {
        if (authentication != null && authentication.getPrincipal() instanceof Jwt jwt) {
            tokenRevocationService.revoke(jwt.getId(), jwt.getExpiresAt());
            auditService.record(
                    AuditEventType.USER_LOGOUT,
                    "SUCCESS",
                    authentication.getName(),
                    authentication.getName(),
                    "Kullanici oturumu kapatildi ve JWT iptal edildi.",
                    Map.of("jti", jwt.getId() != null ? jwt.getId() : "none")
            );
        }
    }

    @GetMapping("/me")
    @Operation(summary = "Aktif kullanici bilgisi", description = "Gecerli JWT token sahibi kullaniciyi dondurur")
    public UserSummary me(Authentication authentication) {
        return userService.getByUsername(authentication.getName());
    }

    private static String clientIp(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            return forwarded.split(",")[0].trim();
        }
        return request.getRemoteAddr() != null ? request.getRemoteAddr() : "unknown";
    }
}
