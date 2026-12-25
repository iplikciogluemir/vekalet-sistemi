package com.vekalet.delegation;

import com.vekalet.delegation.DelegationDtos.DelegationView;
import com.vekalet.delegation.DelegationDtos.GraphNode;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

public interface DelegationGraphGateway {

    void upsertPerson(Long userId, String username, String fullName, String role);

    boolean wouldCreateCycle(Long fromUserId, Long toUserId, LocalDateTime startDate, LocalDateTime endDate);

    boolean hasActiveOverlappingDelegation(
            Long fromUserId,
            Long toUserId,
            LocalDateTime startDate,
            LocalDateTime endDate
    );

    DelegationView createDelegation(
            String delegationId,
            GraphNode from,
            GraphNode to,
            LocalDateTime startDate,
            LocalDateTime endDate,
            String reason,
            LocalDateTime createdAt
    );

    Optional<DelegationView> findDelegationById(String delegationId, LocalDateTime referenceTime);

    Optional<DelegationView> revokeDelegation(String delegationId, LocalDateTime revokedAt, String revokeReason);

    List<DelegationView> findActiveDelegationsForUser(Long userId, LocalDateTime at);

    List<List<String>> findActiveAuthorityChains(Long userId, LocalDateTime at);

    List<DelegationView> findAllDelegations(LocalDateTime referenceTime);

    List<GraphNode> findAllPersons();

    boolean isHealthy();
}
