package dev.vlfors.chainnews.causality.internal.application.analysis;

import java.util.List;
import java.util.Objects;

/** The bounded Sol route decision, separate from Terra admission and semantic outcome. */
public record SolArbitrationDecision(Outcome outcome, List<String> reasonCodes, String policyVersion) {
    public enum Outcome {
        ARBITRATE,
        DEFER,
        PENDING_BUDGET,
        MANUAL_REVIEW
    }

    public SolArbitrationDecision {
        Objects.requireNonNull(outcome, "outcome must not be null");
        reasonCodes = List.copyOf(Objects.requireNonNull(reasonCodes, "reasonCodes must not be null"));
        if (reasonCodes.isEmpty()) throw new IllegalArgumentException("reasonCodes must not be empty");
        if (policyVersion == null || policyVersion.isBlank())
            throw new IllegalArgumentException("policyVersion is required");
    }
}
