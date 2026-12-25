package com.vekalet.user;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.time.LocalDateTime;

public final class UserDtos {

    private UserDtos() {
    }

    /**
     * Public self-registration request.
     * Deliberately contains NO role field: server always assigns RoleName.USER to prevent
     * self-escalation. Privileged roles (TEAM_LEAD, PO, ADMIN) require ADMIN provisioning.
     */
    public record RegisterRequest(
            @NotBlank(message = "Kullanici adi bos olamaz")
            @Size(min = 2, max = 64, message = "Kullanici adi 2-64 karakter olmalidir")
            String username,

            @NotBlank(message = "Ad bos olamaz")
            @Size(max = 64)
            String firstName,

            @NotBlank(message = "Soyad bos olamaz")
            @Size(max = 64)
            String lastName,

            @NotBlank(message = "E-posta bos olamaz")
            @Email(message = "Gecerli bir e-posta adresi giriniz")
            String email,

            @NotBlank(message = "Sifre bos olamaz")
            @Size(min = 8, max = 72, message = "Sifre en az 8 karakter olmalidir")
            String password
    ) {
    }

    public record LoginRequest(
            @NotBlank(message = "Kullanici adi bos olamaz")
            String username,

            @NotBlank(message = "Sifre bos olamaz")
            String password
    ) {
    }

    public record ChangeRoleRequest(
            @NotNull(message = "Yeni rol secilmelidir")
            RoleName role,

            @Size(max = 250)
            String reason
    ) {
    }

    public record ChangeStatusRequest(
            @NotNull(message = "Hesap durumu belirtilmelidir")
            Boolean enabled,

            @Size(max = 250)
            String reason
    ) {
    }

    public record UserSummary(
            Long id,
            String username,
            String firstName,
            String lastName,
            String fullName,
            String email,
            RoleName role,
            String roleDisplayName,
            boolean enabled,
            long authzVersion,
            LocalDateTime createdAt
    ) {
        public static UserSummary from(UserEntity entity) {
            return new UserSummary(
                    entity.getId(),
                    entity.getUsername(),
                    entity.getFirstName(),
                    entity.getLastName(),
                    entity.getFullName(),
                    entity.getEmail(),
                    entity.getRole().getName(),
                    entity.getRole().getName().displayName(),
                    entity.isEnabled(),
                    entity.getAuthzVersion(),
                    entity.getCreatedAt()
            );
        }
    }

    public record AuthResponse(
            String token,
            String tokenType,
            UserSummary user
    ) {
        public static AuthResponse bearer(String token, UserSummary user) {
            return new AuthResponse(token, "Bearer", user);
        }
    }
}
