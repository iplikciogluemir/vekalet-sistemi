package com.vekalet.user;

import com.vekalet.user.UserDtos.UserSummary;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/users")
@Tag(name = "Kullanicilar", description = "Sistemdeki kullanicilar ve rolleri")
public class UserController {

    private final UserService userService;

    public UserController(UserService userService) {
        this.userService = userService;
    }

    @GetMapping
    @Operation(summary = "Tum kullanicilari listele")
    public List<UserSummary> listAll() {
        return userService.listAll();
    }

    @GetMapping("/{id}")
    @Operation(summary = "ID ile kullanici getir")
    public UserSummary getById(@PathVariable Long id) {
        return userService.getById(id);
    }
}
