package com.vekalet;

import com.vekalet.delegation.DelegationDtos.AuthorityCheckResponse;
import com.vekalet.delegation.DelegationDtos.CreateDelegationRequest;
import com.vekalet.delegation.DelegationDtos.DelegationView;
import com.vekalet.delegation.DelegationService;
import com.vekalet.user.RoleName;
import com.vekalet.user.UserDtos.AuthResponse;
import com.vekalet.user.UserDtos.RegisterRequest;
import com.vekalet.user.UserService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.neo4j.core.Neo4jClient;

import java.time.LocalDateTime;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Real Neo4j Cypher integration test. Runs automatically in GitHub Actions CI
 * (or locally via NEO4J_IT=true mvn verify).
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

    @Test
    @DisplayName("Gercek Neo4j uzerinde Person dugumu, DELEGATED_TO iliskisi ve Cypher aktiflik sorgusu")
    void endToEndNeo4jCypherDelegation() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        AuthResponse tl = userService.register(new RegisterRequest(
                "it_tl_" + suffix, "Emir", "Lead", "tl_" + suffix + "@neo4j.test", "StrongPass1!", RoleName.TEAM_LEAD
        ));
        AuthResponse po = userService.register(new RegisterRequest(
                "it_po_" + suffix, "Ayse", "Owner", "po_" + suffix + "@neo4j.test", "StrongPass1!", RoleName.PO
        ));

        Long neo4jPoCount = neo4jClient.query("MATCH (p:Person {userId: $id}) RETURN count(p) AS c")
                .bind(po.user().id()).to("id")
                .fetchAs(Long.class)
                .one()
                .orElse(0L);
        assertThat(neo4jPoCount).isEqualTo(1L);

        LocalDateTime now = LocalDateTime.now();
        DelegationView created = delegationService.grantDelegation(
                tl.user().username(),
                new CreateDelegationRequest(po.user().id(), now.minusMinutes(10), now.plusHours(1), "CI Neo4j IT")
        );

        AuthorityCheckResponse activeCheck = delegationService.checkAuthority(po.user().username(), po.user().id(), now);
        assertThat(activeCheck.hasActiveDelegation()).isTrue();
        assertThat(activeCheck.authoritySource()).isEqualTo("DELEGATED_AUTHORITY");
        assertThat(activeCheck.authorityChains()).isNotEmpty();

        AuthorityCheckResponse expiredCheck = delegationService.checkAuthority(
                po.user().username(), po.user().id(), now.plusHours(5)
        );
        assertThat(expiredCheck.hasActiveDelegation()).isFalse();

        delegationService.revokeDelegation(tl.user().username(), created.delegationId());
        AuthorityCheckResponse revokedCheck = delegationService.checkAuthority(po.user().username(), po.user().id(), now);
        assertThat(revokedCheck.hasActiveDelegation()).isFalse();
    }
}
