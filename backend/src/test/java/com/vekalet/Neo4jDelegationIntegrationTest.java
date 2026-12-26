package com.vekalet;

import com.vekalet.delegation.DelegationDtos.AuthorityCheckResponse;
import com.vekalet.delegation.DelegationDtos.CreateDelegationRequest;
import com.vekalet.delegation.DelegationDtos.DelegationView;
import com.vekalet.delegation.DelegationService;
import com.vekalet.outbox.OutboxService;
import com.vekalet.user.RoleName;
import com.vekalet.user.UserEntity;
import com.vekalet.user.UserService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.neo4j.core.Neo4jClient;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Real Neo4j Cypher integration test verifying authoritative DB + Outbox projection
 * into Neo4j 5, overlap conflict rejection, [start, end) Cypher evaluation, and revocation.
 */
@SpringBootTest
@EnabledIfEnvironmentVariable(named = "NEO4J_IT", matches = "true")
class Neo4jDelegationIntegrationTest {

    @Autowired
    private UserService userService;

    @Autowired
    private DelegationService delegationService;

    @Autowired
    private Neo4jClient neo4jClient;

    @Autowired
    private OutboxService outboxService;

    @Autowired
    private Clock clock;

    @Test
    @DisplayName("Gercek Neo4j uzerinde Outbox Person dugumu, cakisma engeli, [start, end) Cypher sorgusu ve iptal")
    void endToEndNeo4jCypherDelegation() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        UserEntity tl = userService.createAccountWithRole(
                "it_tl_" + suffix, "Emir", "Lead", "tl_" + suffix + "@neo4j.test", "StrongPass1!", RoleName.TEAM_LEAD
        );
        UserEntity po = userService.createAccountWithRole(
                "it_po_" + suffix, "Ayse", "Owner", "po_" + suffix + "@neo4j.test", "StrongPass1!", RoleName.PO
        );
        outboxService.awaitIdle(Duration.ofSeconds(5));

        Long neo4jPoCount = neo4jClient.query("MATCH (p:Person {userId: $id}) RETURN count(p) AS c")
                .bind(po.getId()).to("id")
                .fetchAs(Long.class)
                .one()
                .orElse(0L);
        assertThat(neo4jPoCount).isEqualTo(1L);

        LocalDateTime now = LocalDateTime.now(clock);
        LocalDateTime start = now.minusMinutes(10);
        LocalDateTime end = now.plusHours(1);

        DelegationView created = delegationService.grantDelegation(
                tl.getUsername(),
                new CreateDelegationRequest(po.getId(), start, end, "CI Neo4j IT")
        );
        outboxService.awaitIdle(Duration.ofSeconds(5));

        // Cakisan ikinci vekalet 409 Conflict ile reddedilmeli
        assertThatThrownBy(() -> delegationService.grantDelegation(
                tl.getUsername(),
                new CreateDelegationRequest(po.getId(), now, end.plusHours(1), "Overlap IT")
        ))
                .isInstanceOf(ResponseStatusException.class)
                .extracting(ex -> ((ResponseStatusException) ex).getStatusCode())
                .isEqualTo(HttpStatus.CONFLICT);

        AuthorityCheckResponse activeCheck = delegationService.checkAuthority(po.getUsername(), po.getId(), now);
        assertThat(activeCheck.hasActiveDelegation()).isTrue();
        assertThat(activeCheck.authoritySource()).isEqualTo("DELEGATED_AUTHORITY");
        assertThat(activeCheck.authorityChains()).isNotEmpty();

        // Tam bitis siniri [start, end) -> artik aktif degil
        AuthorityCheckResponse exactEndCheck = delegationService.checkAuthority(po.getUsername(), po.getId(), end);
        assertThat(exactEndCheck.hasActiveDelegation()).isFalse();

        delegationService.revokeDelegation(tl.getUsername(), created.delegationId(), "IT revoke");
        outboxService.awaitIdle(Duration.ofSeconds(5));
        AuthorityCheckResponse revokedCheck = delegationService.checkAuthority(po.getUsername(), po.getId(), now);
        assertThat(revokedCheck.hasActiveDelegation()).isFalse();
    }
}
