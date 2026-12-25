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
    @DisplayName("ProductionSecurityGuard guvensiz ayarlarda startup'i reddeder")
    void rejectsUnsafeProductionSettings() {
        var args = new DefaultApplicationArguments();
        String validSecret = UUID.randomUUID() + "-" + UUID.randomUUID();

        assertThatThrownBy(() -> new ProductionSecurityGuard(validSecret, true, false, "jdbc:postgresql://db:5432/v").run(args))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new ProductionSecurityGuard(validSecret, false, true, "jdbc:postgresql://db:5432/v").run(args))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new ProductionSecurityGuard(validSecret, false, false, "jdbc:h2:mem:test").run(args))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new ProductionSecurityGuard("CHANGE_ME_1234567890123456789012345", false, false, "jdbc:postgresql://db:5432/v").run(args))
                .isInstanceOf(IllegalStateException.class);

        assertThatCode(() -> new ProductionSecurityGuard(validSecret, false, false, "jdbc:postgresql://db:5432/v").run(args))
                .doesNotThrowAnyException();
    }
}
