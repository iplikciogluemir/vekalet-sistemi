package com.vekalet;

import com.vekalet.delegation.DelegationDtos.CreateDelegationRequest;
import com.vekalet.delegation.DelegationService;
import com.vekalet.outbox.OutboxService;
import com.vekalet.user.RoleName;
import com.vekalet.user.UserEntity;
import com.vekalet.user.UserService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Item A proof: With a single-connection HikariCP pool (maximum-pool-size=1),
 * synchronous REQUIRES_NEW inside afterCommit() would IMMEDIATELY deadlock.
 * Async afterCompletion outbox dispatch completes concurrent registrations and delegations
 * with zero connection-pool timeouts or deadlocks.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:pooltest;DB_CLOSE_DELAY=-1",
        "spring.datasource.hikari.maximum-pool-size=2",
        "spring.datasource.hikari.connection-timeout=5000"
})
@ActiveProfiles("test")
class OutboxConnectionPoolLoadTest {

    @Autowired private javax.sql.DataSource dataSource;
    @Autowired private UserService userService;
    @Autowired private DelegationService delegationService;
    @Autowired private OutboxService outboxService;
    @Autowired private Clock clock;

    @Test
    @DisplayName("Madde A: Flyway sonrasi HikariCP pool size = 1'e dusurulup 12 eszamanli kayit+vekalet isleminde deadlock olmadigi kanitlanir")
    void singleConnectionPoolNeverDeadlocksUnderConcurrentOutboxWrites() throws Exception {
        // After Flyway finishes (which needs 2 connections), clamp runtime pool to 1 single connection!
        if (dataSource instanceof com.zaxxer.hikari.HikariDataSource hikari) {
            hikari.setMaximumPoolSize(1);
        }
        String tag = UUID.randomUUID().toString().substring(0, 6);
        UserEntity tl = userService.createAccountWithRole("pool_tl_" + tag, "Pool", "Lead", "ptl_" + tag + "@pool.test", "StrongPass1!", RoleName.TEAM_LEAD);

        var executor = Executors.newFixedThreadPool(6);
        try {
            List<Callable<Long>> tasks = new ArrayList<>();
            LocalDateTime now = LocalDateTime.now(clock).truncatedTo(ChronoUnit.SECONDS);

            for (int i = 0; i < 12; i++) {
                final int idx = i;
                tasks.add(() -> {
                    UserEntity po = userService.createAccountWithRole(
                            "pool_po_" + tag + "_" + idx,
                            "Po",
                            "User" + idx,
                            "ppo_" + tag + "_" + idx + "@pool.test",
                            "StrongPass1!",
                            RoleName.PO
                    );
                    delegationService.grantDelegation(
                            tl.getUsername(),
                            new CreateDelegationRequest(
                                    po.getId(),
                                    now.minusMinutes(1),
                                    now.plusHours(2),
                                    "Pool load test #" + idx
                            )
                    );
                    return po.getId();
                });
            }

            List<Future<Long>> futures = executor.invokeAll(tasks);
            for (Future<Long> f : futures) {
                assertThat(f.get()).isPositive();
            }
        } finally {
            executor.shutdownNow();
        }

        outboxService.awaitIdle(Duration.ofSeconds(10));
        assertThat(outboxService.pendingCount()).isZero();
        assertThat(outboxService.failedCount()).isZero();
    }
}
