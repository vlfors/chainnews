package dev.vlfors.chainnews.causality.analysisresults;

import java.util.Objects;

/** Pure REL-125 decision: technical promotion is free; semantic input changes replay exactly that hypothesis. */
public final class CausalAssessmentReusePolicy {
    private CausalAssessmentReusePolicy() {}

    public static Decision decide(CausalHypothesisSnapshot previous, CausalHypothesisSnapshot current) {
        Objects.requireNonNull(previous);
        Objects.requireNonNull(current);
        if (current.selfCollapsed()) return Decision.RECONCILE_SELF_PAIR;
        return previous.materialFingerprint().equals(current.materialFingerprint()) ? Decision.REUSE : Decision.REPLAY;
    }

    public enum Decision {
        REUSE,
        REPLAY,
        RECONCILE_SELF_PAIR
    }
}
