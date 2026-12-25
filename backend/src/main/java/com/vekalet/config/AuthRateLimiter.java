package com.vekalet.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Fixed-window sliding rate limiter for authentication endpoints (login/register)
 * to mitigate credential stuffing and brute-force abuse.
 */
@Service
public class AuthRateLimiter {

    private final Clock clock;
    private final boolean enabled;
    private final int maxAttempts;
    private final long windowSeconds;
    private final Map<String, Deque<Instant>> attempts = new ConcurrentHashMap<>();

    public AuthRateLimiter(
            Clock clock,
            @Value("${app.security.rate-limit.enabled:true}") boolean enabled,
            @Value("${app.security.rate-limit.max-attempts:20}") int maxAttempts,
            @Value("${app.security.rate-limit.window-seconds:60}") long windowSeconds
    ) {
        this.clock = clock;
        this.enabled = enabled;
        this.maxAttempts = maxAttempts;
        this.windowSeconds = windowSeconds;
    }

    public void checkAllowed(String key) {
        if (!enabled) {
            return;
        }
        Instant now = Instant.now(clock);
        Instant cutoff = now.minusSeconds(windowSeconds);
        Deque<Instant> bucket = attempts.computeIfAbsent(key, _ -> new ArrayDeque<>());

        synchronized (bucket) {
            while (!bucket.isEmpty() && bucket.peekFirst().isBefore(cutoff)) {
                bucket.pollFirst();
            }
            if (bucket.size() >= maxAttempts) {
                throw new ResponseStatusException(
                        HttpStatus.TOO_MANY_REQUESTS,
                        "Cok fazla kimlik dogrulama denemesi yapildi. Lutfen biraz sonra tekrar deneyiniz."
                );
            }
            bucket.addLast(now);
        }
    }

    public void reset() {
        attempts.clear();
    }
}
