package com.vekalet.delegation;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.data.neo4j.core.Neo4jClient;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Ensures idempotent Neo4j unique constraints and lookup indexes exist on startup
 * to prevent duplicate Person nodes and keep authorization Cypher queries fast.
 */
@Component
@Profile("!test")
@Order(Ordered.HIGHEST_PRECEDENCE)
public class Neo4jSchemaInitializer implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(Neo4jSchemaInitializer.class);

    private static final List<String> SCHEMA_STATEMENTS = List.of(
            "CREATE CONSTRAINT person_user_id_unique IF NOT EXISTS FOR (p:Person) REQUIRE p.userId IS UNIQUE",
            "CREATE INDEX person_username_idx IF NOT EXISTS FOR (p:Person) ON (p.username)",
            "CREATE INDEX delegation_id_idx IF NOT EXISTS FOR ()-[d:DELEGATED_TO]-() ON (d.delegationId)",
            "CREATE INDEX delegation_status_idx IF NOT EXISTS FOR ()-[d:DELEGATED_TO]-() ON (d.status)"
    );

    private final Neo4jClient neo4jClient;

    public Neo4jSchemaInitializer(Neo4jClient neo4jClient) {
        this.neo4jClient = neo4jClient;
    }

    @Override
    public void run(ApplicationArguments args) {
        try {
            for (String statement : SCHEMA_STATEMENTS) {
                neo4jClient.query(statement).run();
            }
            log.info("Neo4j benzersizlik kisitlari ve indeksleri dogrulandi ({} ifade).", SCHEMA_STATEMENTS.size());
        } catch (Exception ex) {
            log.warn("Neo4j sema kisitlari uygulanamadi (Neo4j baglantisi kontrol edilmeli): {}", ex.getMessage());
        }
    }
}
