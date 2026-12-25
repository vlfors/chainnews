package dev.vlfors.chainnews.events.relationclaims;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Versioned notification that an article-asserted link between two canonical Events appeared,
 * changed or disappeared. {@code REMOVED} carries no claims.
 */
public record EventRelationClaimLinkChanged(
        UUID messageId,
        UUID linkId,
        UUID causeEventId,
        UUID effectEventId,
        long version,
        Status status,
        List<UUID> claimIds,
        String strongestKind,
        int publisherCount,
        String linkFingerprint,
        UUID correlationId,
        UUID causationId,
        Instant occurredAt,
        int schemaVersion) {

    public static final String EVENT_TYPE = "event-relation-claim.changed";
    public static final String TOPIC = "event-relation-claim.changed.v1";
    public static final int CURRENT_SCHEMA_VERSION = 1;

    public enum Status {
        ACTIVE,
        REMOVED
    }

    public EventRelationClaimLinkChanged {
        Objects.requireNonNull(messageId, "messageId must not be null");
        Objects.requireNonNull(linkId, "linkId must not be null");
        Objects.requireNonNull(causeEventId, "causeEventId must not be null");
        Objects.requireNonNull(effectEventId, "effectEventId must not be null");
        Objects.requireNonNull(status, "status must not be null");
        Objects.requireNonNull(linkFingerprint, "linkFingerprint must not be null");
        Objects.requireNonNull(correlationId, "correlationId must not be null");
        Objects.requireNonNull(causationId, "causationId must not be null");
        Objects.requireNonNull(occurredAt, "occurredAt must not be null");
        claimIds = List.copyOf(claimIds);
        if (causeEventId.equals(effectEventId)) {
            throw new IllegalArgumentException("a link joins two distinct Events");
        }
        if (version <= 0) {
            throw new IllegalArgumentException("version must be positive");
        }
        if ((status == Status.ACTIVE) == claimIds.isEmpty()) {
            throw new IllegalArgumentException("only an ACTIVE link carries claims");
        }
        if (schemaVersion != CURRENT_SCHEMA_VERSION) {
            throw new IllegalArgumentException("schemaVersion must be supported");
        }
    }
}
