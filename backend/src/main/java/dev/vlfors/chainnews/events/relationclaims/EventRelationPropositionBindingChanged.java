package dev.vlfors.chainnews.events.relationclaims;

import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** Public append-only proposition binding change. */
public record EventRelationPropositionBindingChanged(
        UUID messageId,
        int schemaVersion,
        UUID propositionId,
        long bindingVersion,
        String state,
        Optional<UUID> causeEventId,
        Optional<UUID> effectEventId,
        String reasonCode,
        String materialFingerprint,
        UUID correlationId,
        UUID causationId,
        Instant occurredAt) {
    public static final int CURRENT_SCHEMA_VERSION = 1;
    public static final String EVENT_TYPE = "event-relation-proposition-binding.changed";
    public static final String TOPIC = "event-relation-proposition-binding.changed.v1";

    public EventRelationPropositionBindingChanged {
        Objects.requireNonNull(messageId, "messageId must not be null");
        Objects.requireNonNull(propositionId, "propositionId must not be null");
        Objects.requireNonNull(state, "state must not be null");
        causeEventId = Objects.requireNonNull(causeEventId, "causeEventId must not be null");
        effectEventId = Objects.requireNonNull(effectEventId, "effectEventId must not be null");
        Objects.requireNonNull(reasonCode, "reasonCode must not be null");
        Objects.requireNonNull(materialFingerprint, "materialFingerprint must not be null");
        Objects.requireNonNull(correlationId, "correlationId must not be null");
        Objects.requireNonNull(causationId, "causationId must not be null");
        Objects.requireNonNull(occurredAt, "occurredAt must not be null");
        if (schemaVersion != CURRENT_SCHEMA_VERSION || bindingVersion <= 0) {
            throw new IllegalArgumentException("unsupported proposition binding contract");
        }
    }

    public boolean canonicalEvidence() {
        return "BOUND".equals(state);
    }

    public boolean activatesRelation() {
        return false;
    }
}
