package com.vekalet.outbox;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

@Service
public class OutboxService {

    private static final Logger log = LoggerFactory.getLogger(OutboxService.class);

    public static final String EVENT_USER_UPSERTED = "USER_UPSERTED";
    public static final String EVENT_DELEGATION_CREATED = "DELEGATION_CREATED";
    public static final String EVENT_DELEGATION_REVOKED = "DELEGATION_REVOKED";

    private final OutboxEventRepository repository;
    private final OutboxProcessor processor;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final TransactionTemplate txTemplate;
    private final ExecutorService asyncDrainExecutor;
    private final AtomicBoolean drainScheduled = new AtomicBoolean(false);
    private final AtomicBoolean drainRunning = new AtomicBoolean(false);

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
        this.asyncDrainExecutor = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "vekalet-outbox-async");
            t.setDaemon(true);
            return t;
        });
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
            // Dispatch asynchronously AFTER the outer transaction completes so the caller's DB connection
            // is ALWAYS returned to HikariCP before the outbox worker opens its own connection (zero deadlock risk).
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCompletion(int status) {
                    if (status == STATUS_COMMITTED) {
                        triggerAsyncDrain();
                    }
                }
            });
        } else {
            triggerAsyncDrain();
        }
    }

    public void triggerAsyncDrain() {
        if (drainScheduled.compareAndSet(false, true)) {
            asyncDrainExecutor.execute(() -> {
                drainRunning.set(true);
                try {
                    drainScheduled.set(false);
                    processor.processPendingBatch(50);
                } catch (Exception ex) {
                    log.warn("Async outbox drain error (will retry via scheduler): {}", ex.getMessage());
                } finally {
                    drainRunning.set(false);
                    // If another event arrived while draining, run one more coalesced pass
                    if (drainScheduled.get()) {
                        triggerAsyncDrain();
                    }
                }
            });
        }
    }

    /**
     * Waits until scheduled/in-flight async outbox drains finish (used by integration tests).
     */
    public void awaitIdle(Duration timeout) {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            if (!drainScheduled.get() && !drainRunning.get() && repository.countByStatus("PENDING") == 0) {
                return;
            }
            try {
                Thread.sleep(15);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    @PreDestroy
    public void shutdown() {
        asyncDrainExecutor.shutdown();
        try {
            asyncDrainExecutor.awaitTermination(5, TimeUnit.SECONDS);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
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
