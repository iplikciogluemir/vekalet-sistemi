package com.vekalet.delegation;

import com.vekalet.delegation.DelegationDtos.DelegationView;
import com.vekalet.delegation.DelegationDtos.GraphNode;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

public interface DelegationGraphGateway {

    void upsertPerson(Long userId, String username, String fullName, String role);

    DelegationView createDelegation(
            String delegationId,
            GraphNode from,
            GraphNode to,
            LocalDateTime startDate,
            LocalDateTime endDate,
            String reason,
            LocalDateTime createdAt
    );

    Optional<DelegationView> revokeDelegation(String delegationId, LocalDateTime revokedAt);

    List<DelegationView> findActiveDelegationsForUser(Long userId, LocalDateTime at);

    List<List<String>> findActiveAuthorityChains(Long userId, LocalDateTime at);

    List<DelegationView> findAllDelegations(LocalDateTime referenceTime);

    List<GraphNode> findAllPersons();

    boolean isHealthy();
}
