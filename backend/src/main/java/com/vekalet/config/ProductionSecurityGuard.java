package com.vekalet.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.util.Locale;

/**
 * Fails fast on startup in production profile if any unsafe development setting
 * or placeholder secret is accidentally configured.
 */
@Component
@Profile("prod")
@Order(Ordered.HIGHEST_PRECEDENCE)
public class ProductionSecurityGuard implements ApplicationRunner {

    private final String jwtSecret;
    private final String mfaEncryptionKey;
    private final boolean h2ConsoleEnabled;
    private final boolean demoSeedEnabled;
    private final String datasourceUrl;

    public ProductionSecurityGuard(
            @Value("${app.jwt.secret}") String jwtSecret,
            @Value("${app.mfa.encryption-key:${app.jwt.secret}}") String mfaEncryptionKey,
            @Value("${spring.h2.console.enabled:false}") boolean h2ConsoleEnabled,
            @Value("${app.demo.seed-enabled:false}") boolean demoSeedEnabled,
            @Value("${spring.datasource.url}") String datasourceUrl
    ) {
        this.jwtSecret = jwtSecret;
        this.mfaEncryptionKey = mfaEncryptionKey;
        this.h2ConsoleEnabled = h2ConsoleEnabled;
        this.demoSeedEnabled = demoSeedEnabled;
        this.datasourceUrl = datasourceUrl;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (h2ConsoleEnabled) {
            throw new IllegalStateException("Production profilinde H2 Console acik olamaz.");
        }
        if (demoSeedEnabled) {
            throw new IllegalStateException("Production profilinde demo seed acik olamaz.");
        }
        if (datasourceUrl != null && datasourceUrl.toLowerCase(Locale.ROOT).startsWith("jdbc:h2:")) {
            throw new IllegalStateException("Production profilinde H2 In-Memory veritabani kullanilamaz; PostgreSQL yapilandirin.");
        }
        validateSecret(jwtSecret, "JWT_SECRET");
        validateSecret(mfaEncryptionKey, "MFA_ENCRYPTION_KEY");
    }

    private void validateSecret(String secret, String name) {
        String lower = secret == null ? "" : secret.toLowerCase(Locale.ROOT);
        if (secret == null || secret.length() < 32
                || lower.contains("change_me")
                || lower.contains("local-dev")
                || lower.contains("demo")) {
            throw new IllegalStateException("Production profilinde guclu ve rastgele bir " + name + " zorunludur.");
        }
    }
}
