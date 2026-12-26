package com.vekalet.outbox;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.vekalet.delegation.DelegationDtos.GraphNode;
import com.vekalet.delegation.DelegationGraphGateway;
import com.vekalet.outbox.OutboxLeaseCoordinator.ClaimedEvent;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Multi-worker lease-aware outbox processor:
 *  1) Claims head-of-line events per aggregate in a short committed transaction (SKIP LOCKED),
 *     making leases immediately visible to all other backend instances.
 *  2) Dispatches Neo4j projection OUTSIDE any DB transaction.
 *  3) Marks each event PROCESSED or schedules exponential backoff retry in a short transaction.
 */
@Service
public class OutboxProcessor {

    private static final Logger log = LoggerFactory.getLogger(OutboxProcessor.class);
    private static final int MAX_RETRIES = 10;
    private static final long LEASE_SECONDS = 30L;
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};

    private final String workerId = "worker-" + UUID.randomUUID().toString().substring(0, 8);
    private final OutboxLeaseCoordinator leaseCoordinator;
    private final DelegationGraphGateway graphGateway;
    private final ObjectMapper objectMapper;

    public OutboxProcessor(
            OutboxEventRepository outboxRepository,
            OutboxLeaseCoordinator leaseCoordinator,
            DelegationGraphGateway graphGateway,
            ObjectMapper objectMapper,
            MeterRegistry meterRegistry
    ) {
        this.leaseCoordinator = leaseCoordinator;
        this.graphGateway = graphGateway;
        this.objectMapper = objectMapper;

        Gauge.builder("vekalet.outbox.pending", outboxRepository, r -> r.countByStatus("PENDING"))
                .description("Pending outbox events awaiting Neo4j projection")
                .register(meterRegistry);
        Gauge.builder("vekalet.outbox.failed", outboxRepository, r -> r.countByStatus("FAILED"))
                .description("Dead-letter outbox events requiring operator inspection")
                .register(meterRegistry);
    }

    @Scheduled(fixedDelay = 5_000L)
    public void pollAndProcess() {
        processPendingBatch(50);
    }

    public int processPendingBatch(int batchSize) {
        int totalProcessed = 0;
        // Loop up to 5 waves so sequential events on the same aggregate (e.g. CREATE then REVOKE)
        // drain promptly once the head-of-line event succeeds, while never overtaking a failed head.
        for (int wave = 0; wave < 5; wave++) {
            List<ClaimedEvent> claimed = leaseCoordinator.claimHeadOfLineBatch(workerId, batchSize, LEASE_SECONDS);
            if (claimed.isEmpty()) {
                break;
            }
            int waveProcessed = 0;
            for (ClaimedEvent event : claimed) {
                try {
                    dispatchToNeo4j(event);
                    leaseCoordinator.markProcessed(event.id());
                    waveProcessed++;
                    totalProcessed++;
                } catch (Exception ex) {
                    log.warn("Outbox event projection failed (worker={}, id={}, type={}, retry={}): {}",
                            workerId, event.id(), event.eventType(), event.retryCount() + 1, ex.getMessage());
                    leaseCoordinator.markRetry(event.id(), ex.getMessage(), MAX_RETRIES);
                }
            }
            if (waveProcessed == 0) {
                break; // No progress in this wave (all remaining events blocked/failed)
            }
        }
        return totalProcessed;
    }

    private void dispatchToNeo4j(ClaimedEvent event) throws Exception {
        Map<String, Object> payload = objectMapper.readValue(event.payloadJson(), MAP_TYPE);
        switch (event.eventType()) {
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
            default -> throw new IllegalArgumentException("Bilinmeyen outbox olay tipi: " + event.eventType());
        }
    }
}
