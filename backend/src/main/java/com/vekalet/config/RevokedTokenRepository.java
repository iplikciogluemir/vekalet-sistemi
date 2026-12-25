package com.vekalet.config;

import org.springframework.data.jpa.repository.JpaRepository;

import java.time.Instant;

public interface RevokedTokenRepository extends JpaRepository<RevokedTokenEntity, String> {
    long deleteByExpiresAtBefore(Instant cutoff);
}
