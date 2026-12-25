package dev.vlfors.chainnews.events.relationclaims;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * REL-68: a positive semantic proposition between two canonical Events appeared, changed or
 * disappeared. This is not {@code event-relation-claim.changed.v1}: replaying a v1 claim message
 * does not produce a proposition.
 */
public record EventRelationPropositionLinkChanged(
        UUID messageId,
        UUID linkId,
        UUID causeEventId,
        UUID effectEventId,
        long version,
        Status status,
        List<UUID> propositionIds,
        int positiveCount,
        String linkFingerprint,
        UUID correlationId,
        UUID causationId,
        Instant occurredAt,
        int schemaVersion) {
    public static final String EVENT_TYPE = "event-relation-proposition.changed";
    public static final String TOPIC = "event-relation-proposition.changed.v2";
    public static final int CURRENT_SCHEMA_VERSION = 2;

    public enum Status {
        ACTIVE,
        REMOVED
    }

    public EventRelationPropositionLinkChanged {
        Objects.requireNonNull(messageId, "messageId must not be null");
        Objects.requireNonNull(linkId, "linkId must not be null");
        Objects.requireNonNull(causeEventId, "causeEventId must not be null");
        Objects.requireNonNull(effectEventId, "effectEventId must not be null");
        Objects.requireNonNull(status, "status must not be null");
        Objects.requireNonNull(linkFingerprint, "linkFingerprint must not be null");
        Objects.requireNonNull(correlationId, "correlationId must not be null");
        Objects.requireNonNull(causationId, "causationId must not be null");
        Objects.requireNonNull(occurredAt, "occurredAt must not be null");
        propositionIds = List.copyOf(propositionIds);
        if (causeEventId.equals(effectEventId)) {
            throw new IllegalArgumentException("a proposition link joins two distinct Events");
        }
        if (version <= 0) throw new IllegalArgumentException("version must be positive");
        if (schemaVersion != CURRENT_SCHEMA_VERSION) {
            throw new IllegalArgumentException("schemaVersion must be supported");
        }
        if ((status == Status.ACTIVE) == propositionIds.isEmpty() || positiveCount < 0) {
            throw new IllegalArgumentException("only an ACTIVE proposition link carries propositions");
        }
    }
}
