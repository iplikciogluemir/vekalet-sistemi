package com.vekalet.outbox;

import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * Handles short, committed DB transactions for claiming leases and finalizing outbox events
 * so Neo4j network I/O NEVER holds a relational DB connection or uncommitted lease open.
 */
@Component
public class OutboxLeaseCoordinator {

    public record ClaimedEvent(String id, String aggregateType, String aggregateId, String eventType, String payloadJson, int retryCount) {
    }

    private final OutboxEventRepository outboxRepository;
    private final Clock clock;

    public OutboxLeaseCoordinator(OutboxEventRepository outboxRepository, Clock clock) {
        this.outboxRepository = outboxRepository;
        this.clock = clock;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public List<ClaimedEvent> claimHeadOfLineBatch(String workerId, int batchSize, long leaseSeconds) {
        Instant now = Instant.now(clock);
        List<OutboxEventEntity> eligible = outboxRepository.findClaimableHeadOfLineForUpdate(
                now, PageRequest.of(0, batchSize));

        List<ClaimedEvent> claimed = new ArrayList<>(eligible.size());
        for (OutboxEventEntity event : eligible) {
            event.claimLease(workerId, now.plusSeconds(leaseSeconds));
            outboxRepository.save(event);
            claimed.add(new ClaimedEvent(
                    event.getId(),
                    event.getAggregateType(),
                    event.getAggregateId(),
                    event.getEventType(),
                    event.getPayloadJson(),
                    event.getRetryCount()
            ));
        }
        return claimed;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void markProcessed(String eventId) {
        outboxRepository.findById(eventId).ifPresent(event -> {
            event.markProcessed(Instant.now(clock));
            outboxRepository.save(event);
        });
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void markRetry(String eventId, String errorMessage, int maxRetries) {
        outboxRepository.findById(eventId).ifPresent(event -> {
            event.markRetry(Instant.now(clock), errorMessage, maxRetries);
            outboxRepository.save(event);
        });
    }
}
