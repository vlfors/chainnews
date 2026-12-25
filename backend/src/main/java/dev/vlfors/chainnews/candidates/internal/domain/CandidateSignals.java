package dev.vlfors.chainnews.candidates.internal.domain;

import java.util.List;

public record CandidateSignals(
        Double temporalProximityScore,
        Double entityOverlapScore,
        Double typeCompatibilityScore,
        Integer sharedEntityCount,
        Long timeDistanceSeconds,
        Double score,
        List<String> reasonCodes) {
    public CandidateSignals {
        validateScore(temporalProximityScore, "temporalProximityScore");
        validateScore(entityOverlapScore, "entityOverlapScore");
        validateScore(typeCompatibilityScore, "typeCompatibilityScore");
        validateScore(score, "score");
        if (sharedEntityCount != null && sharedEntityCount < 0)
            throw new IllegalArgumentException("sharedEntityCount must not be negative");
        if (timeDistanceSeconds != null && timeDistanceSeconds < 0)
            throw new IllegalArgumentException("timeDistanceSeconds must not be negative");
        reasonCodes = List.copyOf(reasonCodes == null ? List.of() : reasonCodes);
    }

    private static void validateScore(Double value, String name) {
        if (value != null && (!Double.isFinite(value) || value < 0 || value > 1)) {
            throw new IllegalArgumentException(name + " must be within [0,1]");
        }
    }
}
