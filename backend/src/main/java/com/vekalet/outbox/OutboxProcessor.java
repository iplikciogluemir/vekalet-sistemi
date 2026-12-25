package com.vekalet.outbox;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.vekalet.delegation.DelegationDtos.GraphNode;
import com.vekalet.delegation.DelegationGraphGateway;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * Idempotently projects committed relational outbox events into Neo4j.
 * Supports immediate post-commit delivery plus scheduled exponential-backoff retries
 * when Neo4j is temporarily unavailable.
 */
@Service
public class OutboxProcessor {

    private static final Logger log = LoggerFactory.getLogger(OutboxProcessor.class);
    private static final int MAX_RETRIES = 10;
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};

    private final OutboxEventRepository outboxRepository;
    private final DelegationGraphGateway graphGateway;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    public OutboxProcessor(
            OutboxEventRepository outboxRepository,
            DelegationGraphGateway graphGateway,
            ObjectMapper objectMapper,
            Clock clock
    ) {
        this.outboxRepository = outboxRepository;
        this.graphGateway = graphGateway;
        this.objectMapper = objectMapper;
        this.clock = clock;
    }

    @Scheduled(fixedDelay = 5_000L)
    public void pollAndProcess() {
        processPendingBatch(50);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public int processPendingBatch(int batchSize) {
        Instant now = Instant.now(clock);
        List<OutboxEventEntity> pending = outboxRepository
                .findByStatusAndNextAttemptAtLessThanEqualOrderByCreatedAtAsc("PENDING", now, PageRequest.of(0, batchSize));

        int processed = 0;
        for (OutboxEventEntity event : pending) {
            try {
                dispatchToNeo4j(event);
                event.markProcessed(Instant.now(clock));
                processed++;
            } catch (Exception ex) {
                log.warn("Outbox event projection failed (id={}, type={}, retry={}): {}",
                        event.getId(), event.getEventType(), event.getRetryCount() + 1, ex.getMessage());
                event.markRetry(Instant.now(clock), ex.getMessage(), MAX_RETRIES);
            }
            outboxRepository.save(event);
        }
        return processed;
    }

    private void dispatchToNeo4j(OutboxEventEntity event) throws Exception {
        Map<String, Object> payload = objectMapper.readValue(event.getPayloadJson(), MAP_TYPE);
        switch (event.getEventType()) {
            case OutboxService.EVENT_USER_UPSERTED -> graphGateway.upsertPerson(
                    ((Number) payload.get("userId")).longValue(),
                    (String) payload.get("username"),
                    (String) payload.get("fullName"),
                    (String) payload.get("role")
            );
            case OutboxService.EVENT_DELEGATION_CREATED -> graphGateway.createDelegation(
                    (String) payload.get("delegationId"),
                    new GraphNode(
                            ((Number) payload.get("fromUserId")).longValue(),
                            (String) payload.get("fromUsername"),
                            (String) payload.get("fromFullName"),
                            (String) payload.get("fromRole")
                    ),
                    new GraphNode(
                            ((Number) payload.get("toUserId")).longValue(),
                            (String) payload.get("toUsername"),
                            (String) payload.get("toFullName"),
                            (String) payload.get("toRole")
                    ),
                    LocalDateTime.parse((String) payload.get("startDate")),
                    LocalDateTime.parse((String) payload.get("endDate")),
                    (String) payload.get("reason"),
                    LocalDateTime.parse((String) payload.get("createdAt"))
            );
            case OutboxService.EVENT_DELEGATION_REVOKED -> graphGateway.revokeDelegation(
                    (String) payload.get("delegationId"),
                    LocalDateTime.parse((String) payload.get("revokedAt")),
                    (String) payload.get("revokeReason")
            );
            default -> log.warn("Unknown outbox eventType ignored: {}", event.getEventType());
        }
    }
}
