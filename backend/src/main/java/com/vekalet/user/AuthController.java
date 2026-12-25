package com.vekalet.user;

import com.vekalet.audit.AuditEventType;
import com.vekalet.audit.AuditService;
import com.vekalet.config.AuthRateLimiter;
import com.vekalet.config.ClientIpResolver;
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
@Tag(name = "Kimlik Yonetimi", description = "Public USER kaydi, giris, kalici JWT iptali ve oturum islemleri")
public class AuthController {

    private final UserService userService;
    private final AuthRateLimiter rateLimiter;
    private final ClientIpResolver clientIpResolver;
    private final TokenRevocationService tokenRevocationService;
    private final AuditService auditService;

    public AuthController(
            UserService userService,
            AuthRateLimiter rateLimiter,
            ClientIpResolver clientIpResolver,
            TokenRevocationService tokenRevocationService,
            AuditService auditService
    ) {
        this.userService = userService;
        this.rateLimiter = rateLimiter;
        this.clientIpResolver = clientIpResolver;
        this.tokenRevocationService = tokenRevocationService;
        this.auditService = auditService;
    }

    @PostMapping("/register")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(
            summary = "Public kullanici kaydi (sabit USER rolu)",
            description = "Guvenlik geregi tum public kayitlar USER roluyle olusturulur; yetkili roller ADMIN tarafindan atanir"
    )
    public AuthResponse register(@Valid @RequestBody RegisterRequest request, HttpServletRequest httpRequest) {
        rateLimiter.checkAllowed("register:" + clientIpResolver.resolve(httpRequest));
        return userService.register(request);
    }

    @PostMapping("/login")
    @Operation(summary = "Kullanici girisi", description = "BCrypt dogrulamasi sonrasi authzVersion iceren JWT Bearer token uretir")
    public AuthResponse login(@Valid @RequestBody LoginRequest request, HttpServletRequest httpRequest) {
        String ip = clientIpResolver.resolve(httpRequest);
        rateLimiter.checkAllowed("login:" + ip + ":" + request.username().trim().toLowerCase());
        return userService.login(request);
    }

    @PostMapping("/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Oturumu kapat ve tokeni kalici olarak iptal et")
    public void logout(Authentication authentication) {
        if (authentication != null && authentication.getPrincipal() instanceof Jwt jwt) {
            Number uid = jwt.getClaim("uid");
            tokenRevocationService.revoke(jwt.getId(), uid != null ? uid.longValue() : null, jwt.getExpiresAt());
            auditService.record(
                    AuditEventType.USER_LOGOUT,
                    "SUCCESS",
                    authentication.getName(),
                    authentication.getName(),
                    "Kullanici oturumu kapatildi ve JWT kalici iptal listesine eklendi.",
                    Map.of("jti", jwt.getId() != null ? jwt.getId() : "none")
            );
        }
    }

    @GetMapping("/me")
    @Operation(summary = "Aktif kullanici bilgisi")
    public UserSummary me(Authentication authentication) {
        return userService.getByUsername(authentication.getName());
    }
}
