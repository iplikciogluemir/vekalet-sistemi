package com.vekalet;

import com.vekalet.audit.AuditEventRepository;
import com.vekalet.config.TokenRevocationService;
import com.vekalet.delegation.DelegationDtos.CreateDelegationRequest;
import com.vekalet.delegation.DelegationService;
import com.vekalet.delegation.store.DelegationJpaRepository;
import com.vekalet.outbox.OutboxEventRepository;
import com.vekalet.user.RoleName;
import com.vekalet.user.UserEntity;
import com.vekalet.user.UserService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Verifies Flyway V1 migration + Hibernate ddl-auto=validate + JPA repositories
 * against a real PostgreSQL 17 instance (runs in GitHub Actions CI with POSTGRES_IT=true).
 */
@SpringBootTest
@ActiveProfiles("test")
@EnabledIfEnvironmentVariable(named = "POSTGRES_IT", matches = "true")
class PostgresFlywayIntegrationTest {

    @Autowired
    private UserService userService;

    @Autowired
    private DelegationService delegationService;

    @Autowired
    private DelegationJpaRepository delegationJpaRepository;

    @Autowired
    private TokenRevocationService tokenRevocationService;

    @Autowired
    private AuditEventRepository auditEventRepository;

    @Autowired
    private OutboxEventRepository outboxEventRepository;

    @Autowired
    private Clock clock;

    @Test
    @DisplayName("Gercek PostgreSQL 17 uzerinde Flyway migrasyonu, ddl-auto=validate ve tum tablolar calisir")
    void postgresFlywayAndRepositoriesWorkEndToEnd() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        UserEntity tl = userService.createAccountWithRole(
                "pg_tl_" + suffix, "Emir", "PG", "pgtl_" + suffix + "@pg.test", "StrongPass1!", RoleName.TEAM_LEAD
        );
        UserEntity po = userService.createAccountWithRole(
                "pg_po_" + suffix, "Ayse", "PG", "pgpo_" + suffix + "@pg.test", "StrongPass1!", RoleName.PO
        );

        LocalDateTime now = LocalDateTime.now(clock);
        var created = delegationService.grantDelegation(
                tl.getUsername(),
                new CreateDelegationRequest(po.getId(), now.minusMinutes(5), now.plusHours(1), "PostgreSQL Flyway IT")
        );

        assertThat(delegationJpaRepository.findById(created.delegationId())).isPresent();
        assertThat(auditEventRepository.count()).isGreaterThan(0L);
        assertThat(outboxEventRepository.count()).isGreaterThan(0L);

        String jti = UUID.randomUUID().toString();
        tokenRevocationService.revoke(jti, tl.getId(), Instant.now(clock).plusSeconds(600));
        assertThat(tokenRevocationService.isRevoked(jti)).isTrue();
    }
}
