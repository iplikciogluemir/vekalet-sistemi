package com.vekalet;

import com.vekalet.config.ProductionSecurityGuard;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.DefaultApplicationArguments;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ProductionSecurityGuardTest {

    @Test
    @DisplayName("ProductionSecurityGuard guvensiz ayarlarda, zayif MFA anahtarinda ve CHANGE_ME bootstrap parolasinda startup'i reddeder")
    void rejectsUnsafeProductionSettings() {
        var args = new DefaultApplicationArguments();
        String validSecret = UUID.randomUUID() + "-" + UUID.randomUUID();
        String validMfaKey = UUID.randomUUID() + "-" + UUID.randomUUID();
        String validAdminPass = "Prod#" + UUID.randomUUID().toString().substring(0, 14);

        assertThatThrownBy(() -> new ProductionSecurityGuard(validSecret, validMfaKey, "", true, false, "jdbc:postgresql://db:5432/v").run(args))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new ProductionSecurityGuard(validSecret, validMfaKey, "", false, true, "jdbc:postgresql://db:5432/v").run(args))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new ProductionSecurityGuard(validSecret, validMfaKey, "", false, false, "jdbc:h2:mem:test").run(args))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new ProductionSecurityGuard("CHANGE_ME_1234567890123456789012345", validMfaKey, "", false, false, "jdbc:postgresql://db:5432/v").run(args))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new ProductionSecurityGuard(validSecret, "local-dev-weak-key-123456789012345678", "", false, false, "jdbc:postgresql://db:5432/v").run(args))
                .isInstanceOf(IllegalStateException.class);
        // Item B: placeholder bootstrap admin password MUST be rejected in prod
        assertThatThrownBy(() -> new ProductionSecurityGuard(validSecret, validMfaKey, "CHANGE_ME_STRONG_ADMIN_PASSWORD_12PLUS", false, false, "jdbc:postgresql://db:5432/v").run(args))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new ProductionSecurityGuard(validSecret, validMfaKey, "short123", false, false, "jdbc:postgresql://db:5432/v").run(args))
                .isInstanceOf(IllegalStateException.class);

        assertThatCode(() -> new ProductionSecurityGuard(validSecret, validMfaKey, validAdminPass, false, false, "jdbc:postgresql://db:5432/v").run(args))
                .doesNotThrowAnyException();
    }
}
