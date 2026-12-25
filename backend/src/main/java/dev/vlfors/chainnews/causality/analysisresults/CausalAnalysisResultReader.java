package dev.vlfors.chainnews.causality.analysisresults;

import java.util.Optional;
import java.util.UUID;

/** Exact immutable detail by {@code analysisId}; empty while the result is not committed. */
public interface CausalAnalysisResultReader {
    Optional<CausalAnalysisDetail> findByAnalysisId(UUID analysisId);

    /**
     * Whether this analysis is still the current generation for its target. A reader that cannot
     * see the target state treats the loaded analysis as current.
     */
    default boolean stillCurrent(CausalAnalysisDetail detail) {
        return true;
    }
}
