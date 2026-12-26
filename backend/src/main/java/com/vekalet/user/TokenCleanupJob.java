package com.vekalet.user;

import com.vekalet.config.RevokedTokenRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;

/**
 * Periodically purges expired refresh tokens, password reset tokens, and revoked JWT JTI records
 * to keep auth tables bounded in long-running production deployments.
 */
@Component
public class TokenCleanupJob {

    private static final Logger log = LoggerFactory.getLogger(TokenCleanupJob.class);

    private final RefreshTokenRepository refreshTokenRepository;
    private final PasswordResetTokenRepository passwordResetTokenRepository;
    private final RevokedTokenRepository revokedTokenRepository;
    private final Clock clock;

    public TokenCleanupJob(
            RefreshTokenRepository refreshTokenRepository,
            PasswordResetTokenRepository passwordResetTokenRepository,
            RevokedTokenRepository revokedTokenRepository,
            Clock clock
    ) {
        this.refreshTokenRepository = refreshTokenRepository;
        this.passwordResetTokenRepository = passwordResetTokenRepository;
        this.revokedTokenRepository = revokedTokenRepository;
        this.clock = clock;
    }

    @Scheduled(fixedDelay = 3_600_000L, initialDelay = 60_000L)
    @Transactional
    public void purgeExpiredTokens() {
        Instant now = Instant.now(clock);
        // Keep recently expired refresh tokens for 24h so reuse detection still works briefly
        Instant refreshCutoff = now.minus(24, ChronoUnit.HOURS);
        long deletedRefresh = refreshTokenRepository.deleteByExpiresAtBefore(refreshCutoff);
        long deletedReset = passwordResetTokenRepository.deleteByExpiresAtBefore(now);
        long deletedRevoked = revokedTokenRepository.deleteByExpiresAtBefore(now);

        if (deletedRefresh > 0 || deletedReset > 0 || deletedRevoked > 0) {
            log.info("Suresi dolan tokenlar temizlendi (refresh={}, reset={}, revokedJwt={})",
                    deletedRefresh, deletedReset, deletedRevoked);
        }
    }
}
