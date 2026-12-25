package com.vekalet.config;

import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Distributed rate limiter backed by atomic Redis INCR+EXPIRE Lua script.
 *
 * Outage policy:
 *  - When Redis is reachable: all backend instances share exact atomic counters with TTL.
 *  - If Redis is temporarily unreachable: degrades safely to a bounded local sliding window
 *    (fail-open with local cap) and increments the `vekalet.ratelimit.redis.fallback` metric
 *    so availability is preserved without unbounded memory growth.
 */
@Service
public class AuthRateLimiter {

    private static final Logger log = LoggerFactory.getLogger(AuthRateLimiter.class);
    private static final int MAX_LOCAL_BUCKETS = 10_000;

    private static final DefaultRedisScript<Long> ATOMIC_INCR_EXPIRE = new DefaultRedisScript<>(
            """
            local current = redis.call('INCR', KEYS[1])
            if current == 1 then
                redis.call('EXPIRE', KEYS[1], tonumber(ARGV[1]))
            end
            return current
            """,
            Long.class
    );

    private final Clock clock;
    private final ObjectProvider<StringRedisTemplate> redisTemplateProvider;
    private final MeterRegistry meterRegistry;
    private final boolean enabled;
    private final boolean redisEnabled;
    private final int defaultMaxAttempts;
    private final long defaultWindowSeconds;
    private final Map<String, Deque<Instant>> localAttempts = new ConcurrentHashMap<>();

    public AuthRateLimiter(
            Clock clock,
            ObjectProvider<StringRedisTemplate> redisTemplateProvider,
            MeterRegistry meterRegistry,
            @Value("${app.security.rate-limit.enabled:true}") boolean enabled,
            @Value("${app.redis.rate-limit.enabled:true}") boolean redisEnabled,
            @Value("${app.security.rate-limit.max-attempts:20}") int defaultMaxAttempts,
            @Value("${app.security.rate-limit.window-seconds:60}") long defaultWindowSeconds
    ) {
        this.clock = clock;
        this.redisTemplateProvider = redisTemplateProvider;
        this.meterRegistry = meterRegistry;
        this.enabled = enabled;
        this.redisEnabled = redisEnabled;
        this.defaultMaxAttempts = defaultMaxAttempts;
        this.defaultWindowSeconds = defaultWindowSeconds;
    }

    public void checkAllowed(String key) {
        checkAllowed("auth", key, defaultMaxAttempts, defaultWindowSeconds);
    }

    public void checkAllowed(String category, String key, int maxAttempts, long windowSeconds) {
        if (!enabled) {
            return;
        }
        String namespacedKey = "vekalet:rl:" + category + ":" + key;

        if (redisEnabled) {
            StringRedisTemplate redis = redisTemplateProvider.getIfAvailable();
            if (redis != null) {
                try {
                    Long count = redis.execute(
                            ATOMIC_INCR_EXPIRE,
                            List.of(namespacedKey),
                            String.valueOf(windowSeconds)
                    );
                    if (count != null && count > maxAttempts) {
                        meterRegistry.counter("vekalet.ratelimit.rejected", "category", category, "store", "redis").increment();
                        throw tooManyRequests();
                    }
                    return;
                } catch (ResponseStatusException rse) {
                    throw rse;
                } catch (Exception ex) {
                    meterRegistry.counter("vekalet.ratelimit.redis.fallback", "category", category).increment();
                    log.debug("Redis rate-limit unavailable ({}); falling back to bounded local window.", ex.getMessage());
                }
            }
        }

        checkLocalFallback(category, namespacedKey, maxAttempts, windowSeconds);
    }

    private void checkLocalFallback(String category, String key, int maxAttempts, long windowSeconds) {
        if (localAttempts.size() >= MAX_LOCAL_BUCKETS && !localAttempts.containsKey(key)) {
            localAttempts.clear();
        }
        Instant now = Instant.now(clock);
        Instant cutoff = now.minusSeconds(windowSeconds);
        Deque<Instant> bucket = localAttempts.computeIfAbsent(key, _ -> new ArrayDeque<>());

        synchronized (bucket) {
            while (!bucket.isEmpty() && bucket.peekFirst().isBefore(cutoff)) {
                bucket.pollFirst();
            }
            if (bucket.size() >= maxAttempts) {
                meterRegistry.counter("vekalet.ratelimit.rejected", "category", category, "store", "local").increment();
                throw tooManyRequests();
            }
            bucket.addLast(now);
        }
    }

    private static ResponseStatusException tooManyRequests() {
        return new ResponseStatusException(
                HttpStatus.TOO_MANY_REQUESTS,
                "Cok fazla kimlik dogrulama veya hassas islem denemesi yapildi. Lutfen biraz sonra tekrar deneyiniz."
        );
    }

    public void reset() {
        localAttempts.clear();
    }
}
