package dev.vlfors.chainnews.events.internal.application.resolution.retrieval;

import java.util.Objects;

/**
 * Versioned limits and threshold used to retrieve candidate mentions/events.
 */
public record CandidateRetrievalPolicy(String version, int eventLimit, int mentionPoolLimit, double minimumSimilarity) {

    public static final String VERSION = "event-candidate-retrieval-v3";

    public CandidateRetrievalPolicy {
        version = requireText(version, "version");
        if (eventLimit <= 0) {
            throw new IllegalArgumentException("eventLimit must be positive");
        }
        if (mentionPoolLimit < eventLimit) {
            throw new IllegalArgumentException("mentionPoolLimit must be greater than or equal to eventLimit");
        }
        if (!Double.isFinite(minimumSimilarity) || minimumSimilarity < -1.0 || minimumSimilarity > 1.0) {
            throw new IllegalArgumentException("minimumSimilarity must be finite and between -1 and 1");
        }
    }

    private static String requireText(String value, String name) {
        Objects.requireNonNull(value, name + " must not be null");
        var normalized = value.strip();
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return normalized;
    }
}
