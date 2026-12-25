package com.vekalet.delegation;

import org.springframework.data.neo4j.repository.Neo4jRepository;

public interface PersonGraphRepository extends Neo4jRepository<PersonNode, Long> {
}
