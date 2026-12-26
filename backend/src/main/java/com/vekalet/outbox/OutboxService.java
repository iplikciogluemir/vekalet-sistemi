package com.vekalet.outbox;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
public class OutboxService {

    public static final String EVENT_USER_UPSERTED = "USER_UPSERTED";
    public static final String EVENT_DELEGATION_CREATED = "DELEGATION_CREATED";
    public static final String EVENT_DELEGATION_REVOKED = "DELEGATION_REVOKED";

    private final OutboxEventRepository repository;
    private final OutboxProcessor processor;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final TransactionTemplate txTemplate;

    public OutboxService(
            OutboxEventRepository repository,
            OutboxProcessor processor,
            ObjectMapper objectMapper,
            Clock clock,
            PlatformTransactionManager transactionManager
    ) {
        this.repository = repository;
        this.processor = processor;
        this.objectMapper = objectMapper;
        this.clock = clock;
        this.txTemplate = new TransactionTemplate(transactionManager);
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

    @Transactional(readOnly = true)
    public List<OutboxEventEntity> listFailedEvents() {
        return repository.findByStatusOrderByCreatedAtDesc("FAILED");
    }

    public Map<String, Object> replayFailedEvent(String eventId) {
        txTemplate.executeWithoutResult(status -> {
            OutboxEventEntity event = repository.findById(eventId)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Outbox olayi bulunamadi."));
            event.resetForReplay(Instant.now(clock));
            repository.save(event);
        });
        int processed = processor.processPendingBatch(10);
        return Map.of("eventId", eventId, "replayed", true, "processedInBatch", processed);
    }

    public long pendingCount() {
        return repository.countByStatus("PENDING");
    }

    public long failedCount() {
        return repository.countByStatus("FAILED");
    }
}
