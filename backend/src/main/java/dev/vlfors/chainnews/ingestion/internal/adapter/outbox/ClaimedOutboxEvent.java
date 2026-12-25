package dev.vlfors.chainnews.ingestion.internal.adapter.outbox;

import java.time.Instant;
import java.util.UUID;

record ClaimedOutboxEvent(
        UUID eventId,
        UUID correlationId,
        String topic,
        String partitionKey,
        String payload,
        int attemptCount,
        UUID lockToken,
        Instant queuedAt) {}
