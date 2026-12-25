package dev.vlfors.chainnews.ingestion.internal.application.port;

import java.time.Instant;
import java.util.UUID;

public interface DeadOutboxEventStore {

    OutboxRequeueResult requeue(UUID eventId, Instant requeuedAt);
}
