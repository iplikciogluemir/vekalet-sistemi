package com.vekalet.config;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;

/**
 * Persistent relational-DB-backed JWT revocation list keyed by JWT ID (jti).
 * Survives backend restarts and is shared across horizontally scaled instances.
 */
@Service
public class TokenRevocationService {

    private final RevokedTokenRepository repository;
    private final Clock clock;

    public TokenRevocationService(RevokedTokenRepository repository, Clock clock) {
        this.repository = repository;
        this.clock = clock;
    }

    @Transactional
    public void revoke(String jti, Long userId, Instant expiresAt) {
        if (jti == null || jti.isBlank()) {
            return;
        }
        Instant now = Instant.now(clock);
        Instant expiry = expiresAt != null ? expiresAt : now.plusSeconds(3600);
        if (!repository.existsById(jti)) {
            repository.save(new RevokedTokenEntity(jti, userId, expiry, now));
        }
    }

    public boolean isRevoked(String jti) {
        if (jti == null || jti.isBlank()) {
            return false;
        }
        return repository.findById(jti)
                .map(entry -> entry.getExpiresAt().isAfter(Instant.now(clock)))
                .orElse(false);
    }

    @Scheduled(fixedDelay = 300_000L)
    @Transactional
    public void pruneExpired() {
        repository.deleteByExpiresAtBefore(Instant.now(clock));
    }

    @Transactional
    public void clear() {
        repository.deleteAll();
    }
}
