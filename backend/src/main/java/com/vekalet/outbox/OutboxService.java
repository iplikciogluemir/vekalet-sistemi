package com.vekalet.outbox;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/**
 * Enqueues transactional outbox events inside the active relational DB transaction,
 * then triggers an immediate best-effort afterCommit dispatch to Neo4j so normal
 * operations stay near real-time while outages degrade cleanly to scheduled retries.
 */
@Service
public class OutboxService {

    public static final String EVENT_USER_UPSERTED = "USER_UPSERTED";
    public static final String EVENT_DELEGATION_CREATED = "DELEGATION_CREATED";
    public static final String EVENT_DELEGATION_REVOKED = "DELEGATION_REVOKED";

    private final OutboxEventRepository repository;
    private final OutboxProcessor processor;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    public OutboxService(
            OutboxEventRepository repository,
            OutboxProcessor processor,
            ObjectMapper objectMapper,
            Clock clock
    ) {
        this.repository = repository;
        this.processor = processor;
        this.objectMapper = objectMapper;
        this.clock = clock;
    }

    public void enqueue(String aggregateType, String aggregateId, String eventType, Map<String, Object> payload) {
        String json;
        try {
            json = objectMapper.writeValueAsString(payload);
        } catch (Exception ex) {
            throw new IllegalStateException("Outbox payload serilestirilemedi", ex);
        }

        repository.save(new OutboxEventEntity(
                UUID.randomUUID().toString(),
                aggregateType,
                aggregateId,
                eventType,
                json,
                Instant.now(clock)
        ));

        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    processor.processPendingBatch(20);
                }
            });
        }
    }

    public long pendingCount() {
        return repository.countByStatus("PENDING");
    }

    public long failedCount() {
        return repository.countByStatus("FAILED");
    }
}
