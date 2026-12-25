package dev.vlfors.chainnews.validation.internal.application.port;

import java.util.Optional;
import java.util.UUID;

/** Exact immutable assessment detail by {@code analysisId}; never a direct read of causality tables. */
public interface CausalAnalysisResultLookup {
    Optional<AssessmentDetail> find(UUID analysisId);
}
