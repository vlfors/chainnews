package dev.vlfors.chainnews.events.internal.application.resolution.retrieval;

import java.util.Objects;
import java.util.UUID;

/**
 * Versioned active mention-to-event assignment read for candidate grouping.
 */
public record ActiveAssignmentSnapshot(
        UUID mentionId, UUID assignmentId, long assignmentVersion, UUID eventId, long eventMembershipVersion) {

    public ActiveAssignmentSnapshot {
        Objects.requireNonNull(mentionId, "mentionId must not be null");
        Objects.requireNonNull(assignmentId, "assignmentId must not be null");
        Objects.requireNonNull(eventId, "eventId must not be null");
        if (assignmentVersion < 0) {
            throw new IllegalArgumentException("assignmentVersion must not be negative");
        }
        if (eventMembershipVersion < 0) {
            throw new IllegalArgumentException("eventMembershipVersion must not be negative");
        }
    }
}
