package dev.vlfors.chainnews.candidates.internal.application.port;

import dev.vlfors.chainnews.events.causalendpoints.OpenCausalPropositionChanged;

public interface CandidateOpenHypothesisStore {
    Outcome apply(OpenCausalPropositionChanged changed);

    enum Outcome {
        APPLIED,
        STALE,
        DUPLICATE
    }
}
