package dev.vlfors.chainnews.ingestion.internal.application;

import dev.vlfors.chainnews.ingestion.internal.application.port.DeadOutboxEventStore;
import dev.vlfors.chainnews.ingestion.internal.application.port.OutboxRequeueResult;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.util.Objects;
import java.util.UUID;

@Service
public class RequeueDeadOutboxEvent {

    private final DeadOutboxEventStore store;
    private final Clock clock;

    public RequeueDeadOutboxEvent(DeadOutboxEventStore store, Clock clock) {
        this.store = store;
        this.clock = clock;
    }

    public OutboxRequeueResult execute(UUID eventId) {
        Objects.requireNonNull(eventId, "eventId must not be null");
        return store.requeue(eventId, clock.instant());
    }
}
