package dev.vlfors.chainnews.events.internal.application.event;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** Versioned notification emitted after canonical Event membership changes. */
public record CanonicalEventChanged(
        UUID messageId,
        UUID eventId,
        long membershipVersion,
        UUID correlationId,
        UUID causationId,
        Instant timestamp,
        int schemaVersion) {

    public static final String EVENT_TYPE = "canonical-event.changed";
    public static final int CURRENT_SCHEMA_VERSION = 1;

    public CanonicalEventChanged {
        Objects.requireNonNull(messageId, "messageId must not be null");
        Objects.requireNonNull(eventId, "eventId must not be null");
        Objects.requireNonNull(correlationId, "correlationId must not be null");
        Objects.requireNonNull(causationId, "causationId must not be null");
        Objects.requireNonNull(timestamp, "timestamp must not be null");
        if (membershipVersion <= 0) {
            throw new IllegalArgumentException("membershipVersion must be positive");
        }
        if (schemaVersion != CURRENT_SCHEMA_VERSION) {
            throw new IllegalArgumentException("schemaVersion must be supported");
        }
    }
}
