package dev.vlfors.chainnews.causality.internal.application.port;

import dev.vlfors.chainnews.candidates.targetsets.CandidateOpenHypothesisChanged;

public interface OpenCandidateIntakeStore {
    Outcome apply(CandidateOpenHypothesisChanged changed);

    enum Outcome {
        APPLIED,
        STALE,
        DUPLICATE
    }
}
