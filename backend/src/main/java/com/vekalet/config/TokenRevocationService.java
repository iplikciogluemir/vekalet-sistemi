package com.vekalet.config;

import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * In-memory JWT revocation list keyed by JWT ID (jti).
 * Automatically prunes expired entries so memory remains bounded.
 */
@Service
public class TokenRevocationService {

    private final Clock clock;
    private final Map<String, Instant> revokedTokens = new ConcurrentHashMap<>();

    public TokenRevocationService(Clock clock) {
        this.clock = clock;
    }

    public void revoke(String jti, Instant expiresAt) {
        if (jti == null || jti.isBlank()) {
            return;
        }
        pruneExpired();
        Instant expiry = expiresAt != null ? expiresAt : Instant.now(clock).plusSeconds(3600);
        revokedTokens.put(jti, expiry);
    }

    public boolean isRevoked(String jti) {
        if (jti == null || jti.isBlank()) {
            return false;
        }
        Instant exp = revokedTokens.get(jti);
        if (exp == null) {
            return false;
        }
        if (exp.isBefore(Instant.now(clock))) {
            revokedTokens.remove(jti);
            return false;
        }
        return true;
    }

    public void clear() {
        revokedTokens.clear();
    }

    private void pruneExpired() {
        Instant now = Instant.now(clock);
        revokedTokens.entrySet().removeIf(entry -> entry.getValue().isBefore(now));
    }
}
