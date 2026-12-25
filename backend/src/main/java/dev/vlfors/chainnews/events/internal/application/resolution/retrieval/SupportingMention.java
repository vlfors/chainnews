package dev.vlfors.chainnews.events.internal.application.resolution.retrieval;

import java.util.Objects;
import java.util.UUID;

/**
 * Retrieval and assignment evidence through which an Event was discovered.
 */
public record SupportingMention(
        UUID mentionId, double similarity, int rank, UUID assignmentId, long assignmentVersion) {

    public SupportingMention {
        Objects.requireNonNull(mentionId, "mentionId must not be null");
        Objects.requireNonNull(assignmentId, "assignmentId must not be null");
        if (!Double.isFinite(similarity) || similarity < -1.0 || similarity > 1.0) {
            throw new IllegalArgumentException("similarity must be finite and between -1 and 1");
        }
        if (rank <= 0) {
            throw new IllegalArgumentException("rank must be positive");
        }
        if (assignmentVersion < 0) {
            throw new IllegalArgumentException("assignmentVersion must not be negative");
        }
    }
}
