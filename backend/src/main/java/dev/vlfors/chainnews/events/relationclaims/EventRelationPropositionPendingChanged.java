package dev.vlfors.chainnews.events.relationclaims;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * REL-78 public fact. The resolved side is a canonical Event. The other side is a mention that is
 * not yet that Event, together with a bounded set of admissible Events. None of those alternatives
 * is declared to be the mention. This fact is not an active relation.
 */
public record EventRelationPropositionPendingChanged(
        UUID messageId,
        UUID bindingId,
        UUID propositionId,
        String status,
        UUID resolvedEventId,
        UUID unresolvedMentionId,
        String unresolvedSide,
        List<UUID> admissibleEventIds,
        String fingerprint,
        long version,
        UUID correlationId,
        UUID causationId,
        Instant occurredAt,
        int schemaVersion) {
    public static final String EVENT_TYPE = "event-relation-proposition-pending.changed";
    public static final String TOPIC = "event-relation-proposition-pending.changed.v1";
    public static final int CURRENT_SCHEMA_VERSION = 1;

    public EventRelationPropositionPendingChanged {
        Objects.requireNonNull(messageId, "messageId must not be null");
        Objects.requireNonNull(bindingId, "bindingId must not be null");
        Objects.requireNonNull(propositionId, "propositionId must not be null");
        Objects.requireNonNull(resolvedEventId, "resolvedEventId must not be null");
        Objects.requireNonNull(unresolvedMentionId, "unresolvedMentionId must not be null");
        Objects.requireNonNull(unresolvedSide, "unresolvedSide must not be null");
        Objects.requireNonNull(fingerprint, "fingerprint must not be null");
        Objects.requireNonNull(correlationId, "correlationId must not be null");
        Objects.requireNonNull(causationId, "causationId must not be null");
        Objects.requireNonNull(occurredAt, "occurredAt must not be null");
        admissibleEventIds = List.copyOf(admissibleEventIds);
        if (schemaVersion != CURRENT_SCHEMA_VERSION || version <= 0) {
            throw new IllegalArgumentException("unsupported pending proposition fact");
        }
        if (!"CAUSE".equals(unresolvedSide) && !"EFFECT".equals(unresolvedSide)) {
            throw new IllegalArgumentException("unresolved side must be CAUSE or EFFECT");
        }
    }

    public boolean canonicalClaim() {
        return false;
    }
}
