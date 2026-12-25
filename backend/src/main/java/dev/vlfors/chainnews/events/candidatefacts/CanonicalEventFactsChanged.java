package dev.vlfors.chainnews.events.candidatefacts;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

public record CanonicalEventFactsChanged(
        UUID messageId,
        CanonicalEventFacts facts,
        UUID correlationId,
        UUID causationId,
        Instant occurredAt,
        int schemaVersion) {
    public static final String EVENT_TYPE = "canonical-event.changed.v2";
    public static final int CURRENT_SCHEMA_VERSION = 2;

    public CanonicalEventFactsChanged {
        Objects.requireNonNull(messageId, "messageId must not be null");
        Objects.requireNonNull(facts, "facts must not be null");
        Objects.requireNonNull(correlationId, "correlationId must not be null");
        Objects.requireNonNull(causationId, "causationId must not be null");
        Objects.requireNonNull(occurredAt, "occurredAt must not be null");
        if (schemaVersion != CURRENT_SCHEMA_VERSION) {
            throw new IllegalArgumentException("schemaVersion must be 2");
        }
    }
}
