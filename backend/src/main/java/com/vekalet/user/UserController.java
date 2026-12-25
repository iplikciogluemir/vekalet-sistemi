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
@Tag(name = "Kullanicilar", description = "Organizasyon izolasyonlu kullanici dizini (en az yetki prensibi)")
public class UserController {

    private final UserService userService;

    public UserController(UserService userService) {
        this.userService = userService;
    }

    @GetMapping
    @Operation(
            summary = "Yetkili kullanici listesi",
            description = "ADMIN tum kullanicilari, TEAM_LEAD yalnizca kendi organizasyonunu, diger roller sadece kendisini gorur"
    )
    public List<UserSummary> listAll(Authentication authentication) {
        return userService.listForViewer(authentication.getName());
    }

    @GetMapping("/{id}")
    @Operation(summary = "ID ile kullanici getir")
    public UserSummary getById(@PathVariable Long id, Authentication authentication) {
        return userService.getByIdForViewer(id, authentication.getName());
    }
}
