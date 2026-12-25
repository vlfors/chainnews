package dev.vlfors.chainnews.causality.internal.domain;

import java.util.List;
import java.util.Objects;

/** Deterministic temporal compatibility of {@code source -> target}; never a causal confidence. */
public record TemporalAssessment(
        Relation relation,
        Plausibility plausibility,
        Long gapSeconds,
        List<String> reasonCodes,
        String temporalPolicyVersion) {
    public enum Relation {
        BEFORE,
        OVERLAPS,
        STARTED_BEFORE,
        SAME_START,
        AFTER,
        INDETERMINATE
    }

    public enum Plausibility {
        COMPATIBLE,
        INCOMPATIBLE,
        INDETERMINATE
    }

    public TemporalAssessment {
        Objects.requireNonNull(relation, "relation must not be null");
        Objects.requireNonNull(plausibility, "plausibility must not be null");
        if (gapSeconds != null && gapSeconds < 0) throw new IllegalArgumentException("gapSeconds must not be negative");
        reasonCodes = List.copyOf(reasonCodes);
        Objects.requireNonNull(temporalPolicyVersion, "temporalPolicyVersion must not be null");
    }

    public String canonical() {
        return relation + ":" + plausibility + ":" + gapSeconds + ":" + String.join(",", reasonCodes) + ":"
                + temporalPolicyVersion;
    }
}
