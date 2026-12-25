package dev.vlfors.chainnews.events.internal.application.assignment;

import dev.vlfors.chainnews.events.assignments.EventAssignmentState;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** Complete input for one idempotent assignment-ledger transition. */
public record MentionAssignmentChange(
        UUID mentionId,
        EventAssignmentState state,
        Optional<UUID> eventId,
        String reasonCode,
        String policyVersion,
        UUID correlationId,
        UUID causationId) {
    public MentionAssignmentChange {
        Objects.requireNonNull(mentionId, "mentionId must not be null");
        Objects.requireNonNull(state, "state must not be null");
        eventId = Objects.requireNonNull(eventId, "eventId must not be null");
        Objects.requireNonNull(reasonCode, "reasonCode must not be null");
        Objects.requireNonNull(policyVersion, "policyVersion must not be null");
        Objects.requireNonNull(correlationId, "correlationId must not be null");
        Objects.requireNonNull(causationId, "causationId must not be null");
        if ((state == EventAssignmentState.ASSIGNED) != eventId.isPresent()) {
            throw new IllegalArgumentException("only ASSIGNED may contain eventId");
        }
    }
}
