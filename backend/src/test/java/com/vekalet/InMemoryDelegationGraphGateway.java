package com.vekalet;

import com.vekalet.delegation.DelegationDtos.DelegationView;
import com.vekalet.delegation.DelegationDtos.GraphNode;
import com.vekalet.delegation.DelegationGraphGateway;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

@Component
@Profile("test")
public class InMemoryDelegationGraphGateway implements DelegationGraphGateway {

    private final Map<Long, GraphNode> persons = new ConcurrentHashMap<>();
    private final List<StoredEdge> edges = new CopyOnWriteArrayList<>();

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
    }

    @Override
    public void upsertPerson(Long userId, String username, String fullName, String role) {
        persons.put(userId, new GraphNode(userId, username, fullName, role));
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
        persons.put(from.userId(), from);
        persons.put(to.userId(), to);
        var edge = new StoredEdge(delegationId, from, to, startDate, endDate, reason, "ACTIVE", createdAt);
        edges.add(edge);
        return edge.toView(LocalDateTime.now());
    }

    @Override
    public Optional<DelegationView> revokeDelegation(String delegationId, LocalDateTime revokedAt) {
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
    public List<DelegationView> findActiveDelegationsForUser(Long userId, LocalDateTime at) {
        return edges.stream()
                .filter(e -> e.to().userId().equals(userId))
                .filter(e -> "ACTIVE".equals(e.status()))
                .filter(e -> !at.isBefore(e.startDate()) && !at.isAfter(e.endDate()))
                .sorted(Comparator.comparing(StoredEdge::endDate))
                .map(e -> e.toView(at))
                .toList();
    }

    @Override
    public List<List<String>> findActiveAuthorityChains(Long userId, LocalDateTime at) {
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
        return edges.stream()
                .sorted(Comparator.comparing(StoredEdge::createdAt).reversed())
                .map(e -> e.toView(referenceTime))
                .toList();
    }

    @Override
    public List<GraphNode> findAllPersons() {
        return persons.values().stream()
                .sorted(Comparator.comparing(GraphNode::userId))
                .toList();
    }

    @Override
    public boolean isHealthy() {
        return true;
    }
}
