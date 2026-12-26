package com.vekalet.delegation;

import com.vekalet.delegation.DelegationDtos.DelegationView;
import com.vekalet.delegation.DelegationDtos.GraphNode;
import org.springframework.context.annotation.Profile;
import org.springframework.data.neo4j.core.Neo4jClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

@Repository
@Profile("!test")
public class Neo4jDelegationGraphGateway implements DelegationGraphGateway {

    private static final DateTimeFormatter ISO = DateTimeFormatter.ISO_LOCAL_DATE_TIME;

    private final Neo4jClient neo4jClient;

    public Neo4jDelegationGraphGateway(Neo4jClient neo4jClient) {
        this.neo4jClient = neo4jClient;
    }

    @Override
    @Transactional(transactionManager = "neo4jTransactionManager", propagation = Propagation.REQUIRES_NEW)
    public void upsertPerson(Long userId, String username, String fullName, String role) {
        String cypher = """
                MERGE (p:Person {userId: $userId})
                SET p.username = $username,
                    p.fullName = $fullName,
                    p.role = $role
                RETURN p.userId AS userId
                """;
        neo4jClient.query(cypher)
                .bindAll(Map.of(
                        "userId", userId,
                        "username", username,
                        "fullName", fullName,
                        "role", role
                ))
                .fetch()
                .one();
    }

    @Override
    public boolean wouldCreateCycle(Long fromUserId, Long toUserId, LocalDateTime startDate, LocalDateTime endDate) {
        if (fromUserId.equals(toUserId)) {
            return true;
        }
        // Only time-overlapping ACTIVE edges participate in cycle detection; expired edges never block new delegations.
        String cypher = """
                MATCH path = (to:Person {userId: $toUserId})-[rels:DELEGATED_TO*1..3]->(from:Person {userId: $fromUserId})
                WHERE ALL(r IN rels WHERE r.status = 'ACTIVE'
                                      AND r.startDate < localdatetime($endDate)
                                      AND r.endDate > localdatetime($startDate))
                RETURN count(path) > 0 AS hasCycle
                LIMIT 1
                """;
        return neo4jClient.query(cypher)
                .bindAll(Map.of(
                        "fromUserId", fromUserId,
                        "toUserId", toUserId,
                        "startDate", ISO.format(startDate),
                        "endDate", ISO.format(endDate)
                ))
                .fetchAs(Boolean.class)
                .one()
                .orElse(false);
    }

    @Override
    public boolean hasActiveOverlappingDelegation(
            Long fromUserId,
            Long toUserId,
            LocalDateTime startDate,
            LocalDateTime endDate
    ) {
        String cypher = """
                MATCH (from:Person {userId: $fromUserId})-[d:DELEGATED_TO]->(to:Person {userId: $toUserId})
                WHERE d.status = 'ACTIVE'
                  AND d.startDate < localdatetime($endDate)
                  AND d.endDate > localdatetime($startDate)
                RETURN count(d) > 0 AS overlaps
                LIMIT 1
                """;
        return neo4jClient.query(cypher)
                .bindAll(Map.of(
                        "fromUserId", fromUserId,
                        "toUserId", toUserId,
                        "startDate", ISO.format(startDate),
                        "endDate", ISO.format(endDate)
                ))
                .fetchAs(Boolean.class)
                .one()
                .orElse(false);
    }

    @Override
    @Transactional(transactionManager = "neo4jTransactionManager", propagation = Propagation.REQUIRES_NEW)
    public DelegationView createDelegation(
            String delegationId,
            GraphNode from,
            GraphNode to,
            LocalDateTime startDate,
            LocalDateTime endDate,
            String reason,
            LocalDateTime createdAt
    ) {
        String cypher = """
                MERGE (from:Person {userId: $fromUserId})
                SET from.username = $fromUsername,
                    from.fullName = $fromFullName,
                    from.role = $fromRole
                MERGE (to:Person {userId: $toUserId})
                SET to.username = $toUsername,
                    to.fullName = $toFullName,
                    to.role = $toRole
                MERGE (from)-[d:DELEGATED_TO {delegationId: $delegationId}]->(to)
                ON CREATE SET
                    d.startDate = localdatetime($startDate),
                    d.endDate = localdatetime($endDate),
                    d.reason = $reason,
                    d.status = 'ACTIVE',
                    d.createdAt = localdatetime($createdAt)
                RETURN d.delegationId AS delegationId,
                       from.userId AS fromUserId,
                       from.username AS fromUsername,
                       from.fullName AS fromFullName,
                       from.role AS fromRole,
                       to.userId AS toUserId,
                       to.username AS toUsername,
                       to.fullName AS toFullName,
                       to.role AS toRole,
                       toString(d.startDate) AS startDate,
                       toString(d.endDate) AS endDate,
                       d.reason AS reason,
                       d.status AS status,
                       toString(d.createdAt) AS createdAt
                """;

        return neo4jClient.query(cypher)
                .bindAll(Map.ofEntries(
                        Map.entry("delegationId", delegationId),
                        Map.entry("fromUserId", from.userId()),
                        Map.entry("fromUsername", from.username()),
                        Map.entry("fromFullName", from.fullName()),
                        Map.entry("fromRole", from.role()),
                        Map.entry("toUserId", to.userId()),
                        Map.entry("toUsername", to.username()),
                        Map.entry("toFullName", to.fullName()),
                        Map.entry("toRole", to.role()),
                        Map.entry("startDate", ISO.format(startDate)),
                        Map.entry("endDate", ISO.format(endDate)),
                        Map.entry("reason", reason == null ? "" : reason),
                        Map.entry("createdAt", ISO.format(createdAt))
                ))
                .fetchAs(DelegationView.class)
                .mappedBy((_, record) -> mapDelegation(record, createdAt))
                .one()
                .orElseThrow(() -> new IllegalStateException("Neo4j vekalet iliskisi olusturulamadi."));
    }

    @Override
    public Optional<DelegationView> findDelegationById(String delegationId, LocalDateTime referenceTime) {
        String cypher = """
                MATCH (from:Person)-[d:DELEGATED_TO {delegationId: $delegationId}]->(to:Person)
                RETURN d.delegationId AS delegationId,
                       from.userId AS fromUserId,
                       from.username AS fromUsername,
                       from.fullName AS fromFullName,
                       from.role AS fromRole,
                       to.userId AS toUserId,
                       to.username AS toUsername,
                       to.fullName AS toFullName,
                       to.role AS toRole,
                       toString(d.startDate) AS startDate,
                       toString(d.endDate) AS endDate,
                       d.reason AS reason,
                       d.status AS status,
                       toString(d.createdAt) AS createdAt
                LIMIT 1
                """;
        return neo4jClient.query(cypher)
                .bind(delegationId).to("delegationId")
                .fetchAs(DelegationView.class)
                .mappedBy((_, record) -> mapDelegation(record, referenceTime))
                .one();
    }

    @Override
    @Transactional(transactionManager = "neo4jTransactionManager", propagation = Propagation.REQUIRES_NEW)
    public Optional<DelegationView> revokeDelegation(String delegationId, LocalDateTime revokedAt, String revokeReason) {
        String cypher = """
                MATCH (from:Person)-[d:DELEGATED_TO {delegationId: $delegationId}]->(to:Person)
                SET d.status = 'REVOKED',
                    d.revokedAt = localdatetime($revokedAt),
                    d.revokeReason = $revokeReason
                RETURN d.delegationId AS delegationId,
                       from.userId AS fromUserId,
                       from.username AS fromUsername,
                       from.fullName AS fromFullName,
                       from.role AS fromRole,
                       to.userId AS toUserId,
                       to.username AS toUsername,
                       to.fullName AS toFullName,
                       to.role AS toRole,
                       toString(d.startDate) AS startDate,
                       toString(d.endDate) AS endDate,
                       d.reason AS reason,
                       d.status AS status,
                       toString(d.createdAt) AS createdAt
                LIMIT 1
                """;

        return neo4jClient.query(cypher)
                .bindAll(Map.of(
                        "delegationId", delegationId,
                        "revokedAt", ISO.format(revokedAt),
                        "revokeReason", revokeReason == null ? "" : revokeReason
                ))
                .fetchAs(DelegationView.class)
                .mappedBy((_, record) -> mapDelegation(record, revokedAt))
                .one();
    }

    @Override
    @Transactional(transactionManager = "neo4jTransactionManager", propagation = Propagation.REQUIRES_NEW)
    public int deleteDelegationsNotIn(Set<String> validDelegationIds) {
        String cypher = """
                MATCH ()-[d:DELEGATED_TO]->()
                WHERE NOT d.delegationId IN $validIds
                WITH d
                DELETE d
                RETURN count(d) AS deletedCount
                """;
        return neo4jClient.query(cypher)
                .bind(validDelegationIds == null ? List.of() : List.copyOf(validDelegationIds)).to("validIds")
                .fetchAs(Long.class)
                .one()
                .map(Long::intValue)
                .orElse(0);
    }

    @Override
    public Set<String> findAllDelegationIds() {
        String cypher = "MATCH ()-[d:DELEGATED_TO]->() RETURN d.delegationId AS id";
        return new java.util.HashSet<>(neo4jClient.query(cypher)
                .fetchAs(String.class)
                .all());
    }

    @Override
    @Transactional(transactionManager = "neo4jTransactionManager", propagation = Propagation.REQUIRES_NEW)
    public int deleteDelegationsByIds(Set<String> delegationIds) {
        if (delegationIds == null || delegationIds.isEmpty()) {
            return 0;
        }
        String cypher = """
                MATCH ()-[d:DELEGATED_TO]->()
                WHERE d.delegationId IN $ids
                WITH d
                DELETE d
                RETURN count(d) AS deletedCount
                """;
        return neo4jClient.query(cypher)
                .bind(List.copyOf(delegationIds)).to("ids")
                .fetchAs(Long.class)
                .one()
                .map(Long::intValue)
                .orElse(0);
    }

    @Override
    public List<DelegationView> findActiveDelegationsForUser(Long userId, LocalDateTime at) {
        // Half-open boundary [startDate, endDate): active when startDate <= now < endDate
        String cypher = """
                MATCH (from:Person)-[d:DELEGATED_TO]->(to:Person {userId: $userId})
                WHERE d.status = 'ACTIVE'
                  AND d.startDate <= localdatetime($now)
                  AND d.endDate > localdatetime($now)
                RETURN d.delegationId AS delegationId,
                       from.userId AS fromUserId,
                       from.username AS fromUsername,
                       from.fullName AS fromFullName,
                       from.role AS fromRole,
                       to.userId AS toUserId,
                       to.username AS toUsername,
                       to.fullName AS toFullName,
                       to.role AS toRole,
                       toString(d.startDate) AS startDate,
                       toString(d.endDate) AS endDate,
                       d.reason AS reason,
                       d.status AS status,
                       toString(d.createdAt) AS createdAt
                ORDER BY d.endDate ASC
                LIMIT 50
                """;

        return neo4jClient.query(cypher)
                .bindAll(Map.of(
                        "userId", userId,
                        "now", ISO.format(at)
                ))
                .fetchAs(DelegationView.class)
                .mappedBy((_, record) -> mapDelegation(record, at))
                .all()
                .stream()
                .toList();
    }

    @Override
    public List<List<String>> findActiveAuthorityChains(Long userId, LocalDateTime at) {
        // Bounded direct & guarded path inspection (depth capped at 3, direct policy enforced by domain service)
        String cypher = """
                MATCH path = (origin:Person)-[rels:DELEGATED_TO*1..3]->(target:Person {userId: $userId})
                WHERE ALL(r IN rels WHERE r.status = 'ACTIVE'
                                      AND r.startDate <= localdatetime($now)
                                      AND r.endDate > localdatetime($now))
                RETURN [n IN nodes(path) | n.username + ' (' + n.role + ')'] AS chain
                ORDER BY length(path) ASC
                LIMIT 25
                """;

        return neo4jClient.query(cypher)
                .bindAll(Map.of(
                        "userId", userId,
                        "now", ISO.format(at)
                ))
                .fetch()
                .all()
                .stream()
                .map(row -> {
                    Object raw = row.get("chain");
                    if (raw instanceof List<?> list) {
                        return list.stream().map(Object::toString).toList();
                    }
                    return List.<String>of();
                })
                .filter(chain -> !chain.isEmpty())
                .toList();
    }

    @Override
    public List<DelegationView> findAllDelegations(LocalDateTime referenceTime) {
        String cypher = """
                MATCH (from:Person)-[d:DELEGATED_TO]->(to:Person)
                RETURN d.delegationId AS delegationId,
                       from.userId AS fromUserId,
                       from.username AS fromUsername,
                       from.fullName AS fromFullName,
                       from.role AS fromRole,
                       to.userId AS toUserId,
                       to.username AS toUsername,
                       to.fullName AS toFullName,
                       to.role AS toRole,
                       toString(d.startDate) AS startDate,
                       toString(d.endDate) AS endDate,
                       d.reason AS reason,
                       d.status AS status,
                       toString(d.createdAt) AS createdAt
                ORDER BY d.createdAt DESC
                LIMIT 200
                """;

        return neo4jClient.query(cypher)
                .fetchAs(DelegationView.class)
                .mappedBy((_, record) -> mapDelegation(record, referenceTime))
                .all()
                .stream()
                .toList();
    }

    @Override
    public List<GraphNode> findAllPersons() {
        String cypher = """
                MATCH (p:Person)
                RETURN p.userId AS userId,
                       p.username AS username,
                       p.fullName AS fullName,
                       p.role AS role
                ORDER BY p.userId ASC
                LIMIT 200
                """;

        return neo4jClient.query(cypher)
                .fetchAs(GraphNode.class)
                .mappedBy((_, record) -> new GraphNode(
                        record.get("userId").asLong(),
                        record.get("username").asString(""),
                        record.get("fullName").asString(""),
                        record.get("role").asString("")
                ))
                .all()
                .stream()
                .toList();
    }

    @Override
    public boolean isHealthy() {
        try {
            return neo4jClient.query("RETURN 1 AS ok")
                    .fetch()
                    .one()
                    .isPresent();
        } catch (Exception _) {
            return false;
        }
    }

    private DelegationView mapDelegation(org.neo4j.driver.Record record, LocalDateTime referenceTime) {
        LocalDateTime start = LocalDateTime.parse(record.get("startDate").asString());
        LocalDateTime end = LocalDateTime.parse(record.get("endDate").asString());
        LocalDateTime created = LocalDateTime.parse(record.get("createdAt").asString());
        String storedStatus = record.get("status").asString("ACTIVE");

        return new DelegationView(
                record.get("delegationId").asString(),
                record.get("fromUserId").asLong(),
                record.get("fromUsername").asString(""),
                record.get("fromFullName").asString(""),
                record.get("fromRole").asString(""),
                record.get("toUserId").asLong(),
                record.get("toUsername").asString(""),
                record.get("toFullName").asString(""),
                record.get("toRole").asString(""),
                start,
                end,
                record.get("reason").asString(""),
                storedStatus,
                DelegationView.computeEffectiveStatus(storedStatus, start, end, referenceTime),
                created
        );
    }
}
