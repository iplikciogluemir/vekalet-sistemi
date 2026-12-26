package com.vekalet;

import com.vekalet.delegation.DelegationDtos.DelegationView;
import com.vekalet.delegation.DelegationDtos.GraphNode;
import com.vekalet.delegation.DelegationGraphGateway;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

@Component
@Profile("test")
public class InMemoryDelegationGraphGateway implements DelegationGraphGateway {

    private final Map<Long, GraphNode> persons = new ConcurrentHashMap<>();
    private final List<StoredEdge> edges = new CopyOnWriteArrayList<>();
    private volatile boolean simulateFailure = false;

    private record StoredEdge(
            String delegationId,
            GraphNode from,
            GraphNode to,
            LocalDateTime startDate,
            LocalDateTime endDate,
            String reason,
            String status,
            LocalDateTime createdAt
    ) {
        DelegationView toView(LocalDateTime ref) {
            return new DelegationView(
                    delegationId,
                    from.userId(),
                    from.username(),
                    from.fullName(),
                    from.role(),
                    to.userId(),
                    to.username(),
                    to.fullName(),
                    to.role(),
                    startDate,
                    endDate,
                    reason,
                    status,
                    DelegationView.computeEffectiveStatus(status, startDate, endDate, ref),
                    createdAt
            );
        }
    }

    public void clear() {
        persons.clear();
        edges.clear();
        simulateFailure = false;
    }

    public void setSimulateFailure(boolean simulateFailure) {
        this.simulateFailure = simulateFailure;
    }

    private void checkHealthy() {
        if (simulateFailure) {
            throw new IllegalStateException("Simulated Neo4j outage");
        }
    }

    @Override
    public void upsertPerson(Long userId, String username, String fullName, String role) {
        checkHealthy();
        persons.put(userId, new GraphNode(userId, username, fullName, role));
    }

    @Override
    public boolean wouldCreateCycle(Long fromUserId, Long toUserId, LocalDateTime startDate, LocalDateTime endDate) {
        checkHealthy();
        if (fromUserId.equals(toUserId)) {
            return true;
        }
        Set<Long> visited = new HashSet<>();
        Queue<Long> queue = new ArrayDeque<>();
        queue.add(toUserId);
        while (!queue.isEmpty()) {
            Long current = queue.poll();
            if (current.equals(fromUserId)) {
                return true;
            }
            if (!visited.add(current)) {
                continue;
            }
            for (StoredEdge e : edges) {
                if ("ACTIVE".equals(e.status())
                        && e.startDate().isBefore(endDate)
                        && e.endDate().isAfter(startDate)
                        && e.from().userId().equals(current)) {
                    queue.add(e.to().userId());
                }
            }
        }
        return false;
    }

    @Override
    public boolean hasActiveOverlappingDelegation(
            Long fromUserId,
            Long toUserId,
            LocalDateTime startDate,
            LocalDateTime endDate
    ) {
        checkHealthy();
        return edges.stream()
                .filter(e -> "ACTIVE".equals(e.status()))
                .filter(e -> e.from().userId().equals(fromUserId) && e.to().userId().equals(toUserId))
                .anyMatch(e -> e.startDate().isBefore(endDate) && e.endDate().isAfter(startDate));
    }

    @Override
    public DelegationView createDelegation(
            String delegationId,
            GraphNode from,
            GraphNode to,
            LocalDateTime startDate,
            LocalDateTime endDate,
            String reason,
            LocalDateTime createdAt
    ) {
        checkHealthy();
        persons.put(from.userId(), from);
        persons.put(to.userId(), to);
        var edge = new StoredEdge(delegationId, from, to, startDate, endDate, reason, "ACTIVE", createdAt);
        edges.add(edge);
        return edge.toView(createdAt);
    }

    @Override
    public Optional<DelegationView> findDelegationById(String delegationId, LocalDateTime referenceTime) {
        checkHealthy();
        return edges.stream()
                .filter(e -> e.delegationId().equals(delegationId))
                .findFirst()
                .map(e -> e.toView(referenceTime));
    }

    @Override
    public Optional<DelegationView> revokeDelegation(String delegationId, LocalDateTime revokedAt, String revokeReason) {
        checkHealthy();
        for (int i = 0; i < edges.size(); i++) {
            StoredEdge current = edges.get(i);
            if (current.delegationId().equals(delegationId)) {
                StoredEdge updated = new StoredEdge(
                        current.delegationId(),
                        current.from(),
                        current.to(),
                        current.startDate(),
                        current.endDate(),
                        current.reason(),
                        "REVOKED",
                        current.createdAt()
                );
                edges.set(i, updated);
                return Optional.of(updated.toView(revokedAt));
            }
        }
        return Optional.empty();
    }

    @Override
    public int deleteDelegationsNotIn(Set<String> validDelegationIds) {
        checkHealthy();
        Set<String> keep = validDelegationIds == null ? Set.of() : validDelegationIds;
        int before = edges.size();
        edges.removeIf(e -> !keep.contains(e.delegationId()));
        return before - edges.size();
    }

    @Override
    public Set<String> findAllDelegationIds() {
        checkHealthy();
        Set<String> ids = new HashSet<>();
        for (StoredEdge e : edges) {
            ids.add(e.delegationId());
        }
        return ids;
    }

    @Override
    public int deleteDelegationsByIds(Set<String> delegationIds) {
        checkHealthy();
        if (delegationIds == null || delegationIds.isEmpty()) {
            return 0;
        }
        int before = edges.size();
        edges.removeIf(e -> delegationIds.contains(e.delegationId()));
        return before - edges.size();
    }

    @Override
    public List<DelegationView> findActiveDelegationsForUser(Long userId, LocalDateTime at) {
        checkHealthy();
        // Half-open [startDate, endDate): startDate <= at < endDate
        return edges.stream()
                .filter(e -> e.to().userId().equals(userId))
                .filter(e -> "ACTIVE".equals(e.status()))
                .filter(e -> !at.isBefore(e.startDate()) && at.isBefore(e.endDate()))
                .sorted(Comparator.comparing(StoredEdge::endDate))
                .map(e -> e.toView(at))
                .toList();
    }

    @Override
    public List<List<String>> findActiveAuthorityChains(Long userId, LocalDateTime at) {
        checkHealthy();
        List<List<String>> chains = new ArrayList<>();
        for (DelegationView d : findActiveDelegationsForUser(userId, at)) {
            chains.add(List.of(
                    d.fromUsername() + " (" + d.fromRole() + ")",
                    d.toUsername() + " (" + d.toRole() + ")"
            ));
        }
        return chains;
    }

    @Override
    public List<DelegationView> findAllDelegations(LocalDateTime referenceTime) {
        checkHealthy();
        return edges.stream()
                .sorted(Comparator.comparing(StoredEdge::createdAt).reversed())
                .map(e -> e.toView(referenceTime))
                .toList();
    }

    @Override
    public List<GraphNode> findAllPersons() {
        checkHealthy();
        return persons.values().stream()
                .sorted(Comparator.comparing(GraphNode::userId))
                .toList();
    }

    @Override
    public boolean isHealthy() {
        return !simulateFailure;
    }
}
