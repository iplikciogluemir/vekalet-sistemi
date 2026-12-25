package com.vekalet.user;

import com.vekalet.user.UserDtos.UserSummary;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/users")
@Tag(name = "Kullanicilar", description = "Sistemdeki kullanicilar ve rolleri (en az yetki prensibi)")
public class UserController {

    private final UserService userService;

    public UserController(UserService userService) {
        this.userService = userService;
    }

    @GetMapping
    @Operation(
            summary = "Yetkili kullanici listesi",
            description = "ADMIN ve TEAM_LEAD tum ekip uyelerini, diger roller yalnizca kendi kaydini goruntuler"
    )
    public List<UserSummary> listAll(Authentication authentication) {
        return userService.listForViewer(authentication.getName(), canViewDirectory(authentication));
    }

    @GetMapping("/{id}")
    @Operation(summary = "ID ile kullanici getir")
    public UserSummary getById(@PathVariable Long id, Authentication authentication) {
        return userService.getByIdForViewer(id, authentication.getName(), canViewDirectory(authentication));
    }

    private static boolean canViewDirectory(Authentication auth) {
        return auth.getAuthorities().stream()
                .anyMatch(a -> "ROLE_ADMIN".equals(a.getAuthority()) || "ROLE_TEAM_LEAD".equals(a.getAuthority()));
    }
}
