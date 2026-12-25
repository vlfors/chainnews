package dev.vlfors.chainnews.causality.internal.application.port;

import dev.vlfors.chainnews.causality.analysisresults.CausalHypothesisSnapshot;

public interface OpenHypothesisSnapshotFactory {
    CausalHypothesisSnapshot capture(OpenCandidateHydrationStore.ClaimedCandidate candidate);
}
