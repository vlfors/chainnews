package dev.vlfors.chainnews.causality.internal.application.analysis;

import java.util.List;
import java.util.Objects;

/** Immutable, auditable result of the non-semantic precheck. */
public record StructuralPrecheckResult(StructuralEligibility eligibility, List<String> reasonCodes) {
    public StructuralPrecheckResult {
        Objects.requireNonNull(eligibility, "eligibility must not be null");
        reasonCodes = List.copyOf(Objects.requireNonNull(reasonCodes, "reasonCodes must not be null"));
        if (reasonCodes.stream().anyMatch(code -> code == null || code.isBlank())) {
            throw new IllegalArgumentException("reasonCodes must be non-blank");
        }
    }

    public static StructuralPrecheckResult eligible() {
        return new StructuralPrecheckResult(StructuralEligibility.ELIGIBLE, List.of());
    }
}
