package com.vekalet.user;

import com.vekalet.user.UserDtos.AuthResponse;
import com.vekalet.user.UserDtos.LoginRequest;
import com.vekalet.user.UserDtos.RegisterRequest;
import com.vekalet.user.UserDtos.UserSummary;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/auth")
@Tag(name = "Kimlik Yonetimi (H2)", description = "Kullanici kayit, giris ve JWT oturum islemleri")
public class AuthController {

    private final UserService userService;

    public AuthController(UserService userService) {
        this.userService = userService;
    }

    @PostMapping("/register")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Kullanici kaydi", description = "H2 veritabanina kullanici kaydeder ve ayni ID ile Neo4j Person dugumu olusturur")
    public AuthResponse register(@Valid @RequestBody RegisterRequest request) {
        return userService.register(request);
    }

    @PostMapping("/login")
    @Operation(summary = "Kullanici girisi", description = "BCrypt dogrulamasi sonrasi JWT Bearer token uretir")
    public AuthResponse login(@Valid @RequestBody LoginRequest request) {
        return userService.login(request);
    }

    @GetMapping("/me")
    @Operation(summary = "Aktif kullanici bilgisi", description = "Gecerli JWT token sahibi kullaniciyi dondurur")
    public UserSummary me(Authentication authentication) {
        return userService.getByUsername(authentication.getName());
    }
}
