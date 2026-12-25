package com.vekalet;

import com.vekalet.config.ProductionSecurityGuard;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.DefaultApplicationArguments;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ProductionSecurityGuardTest {

    private static final String STRONG_SECRET = "9f8e7d6c5b4a3210fedcba9876543210abcdef1234567890";

    @Test
    @DisplayName("ProductionSecurityGuard guvensiz ayarlarda startup'i reddeder")
    void rejectsUnsafeProductionSettings() {
        var args = new DefaultApplicationArguments();

        assertThatThrownBy(() -> new ProductionSecurityGuard(STRONG_SECRET, true, false, "jdbc:postgresql://db:5432/v").run(args))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new ProductionSecurityGuard(STRONG_SECRET, false, true, "jdbc:postgresql://db:5432/v").run(args))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new ProductionSecurityGuard(STRONG_SECRET, false, false, "jdbc:h2:mem:test").run(args))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new ProductionSecurityGuard("CHANGE_ME_1234567890123456789012345", false, false, "jdbc:postgresql://db:5432/v").run(args))
                .isInstanceOf(IllegalStateException.class);

        assertThatCode(() -> new ProductionSecurityGuard(STRONG_SECRET, false, false, "jdbc:postgresql://db:5432/v").run(args))
                .doesNotThrowAnyException();
    }
}
