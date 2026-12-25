package com.vekalet.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.data.neo4j.repository.config.EnableNeo4jRepositories;

@Configuration
@Profile("!test")
@EnableNeo4jRepositories(
        basePackages = "com.vekalet.delegation",
        transactionManagerRef = "neo4jTransactionManager"
)
public class Neo4jPersistenceConfig {
}
