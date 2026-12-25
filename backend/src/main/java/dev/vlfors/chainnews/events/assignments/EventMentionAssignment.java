package dev.vlfors.chainnews.events.assignments;

import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** Public immutable snapshot of one assignment version. */
public record EventMentionAssignment(
        UUID mentionId,
        long assignmentVersion,
        EventAssignmentState state,
        Optional<UUID> eventId,
        String reasonCode,
        String policyVersion,
        String materialFingerprint,
        Instant createdAt) {
    public EventMentionAssignment {
        Objects.requireNonNull(mentionId, "mentionId must not be null");
        Objects.requireNonNull(state, "state must not be null");
        eventId = Objects.requireNonNull(eventId, "eventId must not be null");
        Objects.requireNonNull(reasonCode, "reasonCode must not be null");
        Objects.requireNonNull(policyVersion, "policyVersion must not be null");
        Objects.requireNonNull(materialFingerprint, "materialFingerprint must not be null");
        Objects.requireNonNull(createdAt, "createdAt must not be null");
        if (assignmentVersion <= 0) throw new IllegalArgumentException("assignmentVersion must be positive");
        if ((state == EventAssignmentState.ASSIGNED) != eventId.isPresent()) {
            throw new IllegalArgumentException("only ASSIGNED may contain eventId");
        }
    }
}
