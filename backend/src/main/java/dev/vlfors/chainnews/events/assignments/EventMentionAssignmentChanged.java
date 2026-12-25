package dev.vlfors.chainnews.events.assignments;

import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** Durable versioned change contract for mention identity. */
public record EventMentionAssignmentChanged(
        UUID messageId,
        int schemaVersion,
        UUID mentionId,
        long assignmentVersion,
        EventAssignmentState state,
        Optional<UUID> oldEventId,
        Optional<UUID> newEventId,
        String reasonCode,
        String policyVersion,
        String materialFingerprint,
        UUID correlationId,
        UUID causationId,
        Instant occurredAt) {
    public static final int CURRENT_SCHEMA_VERSION = 1;
    public static final String EVENT_TYPE = "event-mention-assignment.changed";
    public static final String TOPIC = "event-mention-assignment.changed.v1";

    public EventMentionAssignmentChanged {
        Objects.requireNonNull(messageId, "messageId must not be null");
        Objects.requireNonNull(mentionId, "mentionId must not be null");
        Objects.requireNonNull(state, "state must not be null");
        oldEventId = Objects.requireNonNull(oldEventId, "oldEventId must not be null");
        newEventId = Objects.requireNonNull(newEventId, "newEventId must not be null");
        Objects.requireNonNull(reasonCode, "reasonCode must not be null");
        Objects.requireNonNull(policyVersion, "policyVersion must not be null");
        Objects.requireNonNull(materialFingerprint, "materialFingerprint must not be null");
        Objects.requireNonNull(correlationId, "correlationId must not be null");
        Objects.requireNonNull(causationId, "causationId must not be null");
        Objects.requireNonNull(occurredAt, "occurredAt must not be null");
        if (schemaVersion != CURRENT_SCHEMA_VERSION || assignmentVersion <= 0) {
            throw new IllegalArgumentException("unsupported assignment change contract");
        }
        if ((state == EventAssignmentState.ASSIGNED) != newEventId.isPresent()) {
            throw new IllegalArgumentException("only ASSIGNED may contain newEventId");
        }
    }
}
