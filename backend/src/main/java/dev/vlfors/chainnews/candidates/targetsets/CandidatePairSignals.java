package dev.vlfors.chainnews.candidates.targetsets;

import java.util.List;

/** Candidate Search signals of one selected pair; informative, never a causal judgement. */
public record CandidatePairSignals(
        double score,
        double temporalProximityScore,
        double entityOverlapScore,
        double typeCompatibilityScore,
        int sharedEntityCount,
        long timeDistanceSeconds,
        List<String> reasonCodes) {
    public CandidatePairSignals {
        reasonCodes = List.copyOf(reasonCodes == null ? List.of() : reasonCodes);
    }
}
