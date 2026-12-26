package com.vekalet.user;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.time.LocalDateTime;
import java.util.List;

public final class UserDtos {

    private UserDtos() {
    }

    /**
     * Public self-registration request.
     * Deliberately contains NO role field: server always assigns RoleName.USER.
     */
    public record RegisterRequest(
            @NotBlank(message = "Kullanici adi bos olamaz")
            @Size(min = 2, max = 64, message = "Kullanici adi 2-64 karakter olmalidir")
            @Pattern(regexp = "^[a-zA-Z0-9._-]+$", message = "Kullanici adi yalnizca harf, rakam, nokta, tire ve alt cizgi icerebilir")
            String username,

            @NotBlank(message = "Ad bos olamaz")
            @Size(max = 64)
            String firstName,

            @NotBlank(message = "Soyad bos olamaz")
            @Size(max = 64)
            String lastName,

            @NotBlank(message = "E-posta bos olamaz")
            @Email(message = "Gecerli bir e-posta adresi giriniz")
            @Size(max = 128)
            String email,

            @NotBlank(message = "Sifre bos olamaz")
            @Size(min = 8, max = 72, message = "Sifre en az 8 karakter olmalidir")
            String password
    ) {
    }

    public record LoginRequest(
            @NotBlank(message = "Kullanici adi bos olamaz")
            @Size(max = 64, message = "Kullanici adi en fazla 64 karakter olabilir")
            String username,

            @NotBlank(message = "Sifre bos olamaz")
            @Size(max = 72, message = "Sifre en fazla 72 karakter olabilir")
            String password,

            @Size(max = 32, message = "Dogrulama kodu en fazla 32 karakter olabilir")
            String totpCode
    ) {
        public LoginRequest(String username, String password) {
            this(username, password, null);
        }
    }

    public record AdminProvisionUserRequest(
            @NotBlank(message = "Kullanici adi bos olamaz")
            @Size(min = 2, max = 64)
            @Pattern(regexp = "^[a-zA-Z0-9._-]+$", message = "Kullanici adi yalnizca harf, rakam, nokta, tire ve alt cizgi icerebilir")
            String username,

            @NotBlank @Size(max = 64) String firstName,
            @NotBlank @Size(max = 64) String lastName,
            @NotBlank @Email @Size(max = 128) String email,
            @NotBlank @Size(min = 8, max = 72) String password,
            @NotNull RoleName role,
            Long organizationId,
            Long teamId
    ) {
    }

    public record RefreshRequest(
            @NotBlank(message = "Refresh token zorunludur")
            String refreshToken
    ) {
    }

    public record ChangePasswordRequest(
            @NotBlank(message = "Mevcut sifre zorunludur")
            String currentPassword,

            @NotBlank(message = "Yeni sifre zorunludur")
            @Size(min = 8, max = 72, message = "Yeni sifre en az 8 karakter olmalidir")
            String newPassword
    ) {
    }

    public record PasswordResetRequest(
            @NotBlank @Email String email
    ) {
    }

    public record PasswordResetConfirmRequest(
            @NotBlank String token,
            @NotBlank @Size(min = 8, max = 72) String newPassword
    ) {
    }

    public record MfaSetupResponse(
            String secret,
            String otpAuthUri,
            List<String> recoveryCodes
    ) {
    }

    public record MfaVerifyRequest(
            @NotBlank String totpCode
    ) {
    }

    public record MfaDisableRequest(
            @NotBlank String password,
            @NotBlank String totpCode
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

    public record ChangeOrganizationRequest(
            @NotNull Long organizationId,
            Long teamId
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
            Long organizationId,
            Long teamId,
            boolean enabled,
            boolean mfaEnabled,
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
                    entity.getOrganizationId(),
                    entity.getTeamId(),
                    entity.isEnabled(),
                    entity.isMfaEnabled(),
                    entity.getAuthzVersion(),
                    entity.getCreatedAt()
            );
        }
    }

    public record AuthResponse(
            String token,
            String refreshToken,
            String tokenType,
            UserSummary user
    ) {
        public static AuthResponse bearer(String token, String refreshToken, UserSummary user) {
            return new AuthResponse(token, refreshToken, "Bearer", user);
        }
    }
}
