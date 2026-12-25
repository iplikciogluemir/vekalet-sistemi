package com.vekalet;

import com.vekalet.config.AuthRateLimiter;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.web.server.ResponseStatusException;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Verifies distributed atomic Redis Lua rate limiting + TTL against a real Redis 7 instance
 * (runs in CI and locally with REDIS_IT=true).
 */
@SpringBootTest(properties = {
        "spring.autoconfigure.exclude=org.springframework.boot.autoconfigure.neo4j.Neo4jAutoConfiguration,org.springframework.boot.autoconfigure.data.neo4j.Neo4jDataAutoConfiguration,org.springframework.boot.autoconfigure.data.neo4j.Neo4jRepositoriesAutoConfiguration",
        "spring.data.neo4j.repositories.enabled=false",
        "app.demo.seed-enabled=false",
        "app.redis.rate-limit.enabled=true"
})
@ActiveProfiles("test")
@EnabledIfEnvironmentVariable(named = "REDIS_IT", matches = "true")
class RedisRateLimiterIntegrationTest {

    @Autowired
    private AuthRateLimiter rateLimiter;

    @Autowired
    private StringRedisTemplate redisTemplate;

    @Test
    @DisplayName("Gercek Redis uzerinde atomik Lua rate limit 429 ve TTL dogrulamasi")
    void redisAtomicRateLimiterEnforcesLimitAndTtl() {
        String key = "it-key-" + UUID.randomUUID();
        for (int i = 0; i < 3; i++) {
            rateLimiter.checkAllowed("redis-it", key, 3, 60);
        }

        assertThatThrownBy(() -> rateLimiter.checkAllowed("redis-it", key, 3, 60))
                .isInstanceOf(ResponseStatusException.class)
                .extracting(ex -> ((ResponseStatusException) ex).getStatusCode())
                .isEqualTo(HttpStatus.TOO_MANY_REQUESTS);

        Long ttl = redisTemplate.getExpire("vekalet:rl:redis-it:" + key);
        assertThat(ttl).isNotNull().isGreaterThan(0L).isLessThanOrEqualTo(60L);
    }
}
