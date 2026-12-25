package dev.vlfors.chainnews.events.internal.application.resolution.retrieval;

import java.util.Objects;
import java.util.UUID;

/**
 * One deterministically ranked mention returned by cosine retrieval.
 */
public record RetrievedMentionCandidate(UUID mentionId, double similarity, int rank) {

    public RetrievedMentionCandidate {
        Objects.requireNonNull(mentionId, "mentionId must not be null");
        if (!Double.isFinite(similarity) || similarity < -1.0 || similarity > 1.0) {
            throw new IllegalArgumentException("similarity must be finite and between -1 and 1");
        }
        if (rank <= 0) {
            throw new IllegalArgumentException("rank must be positive");
        }
    }
}
