package dev.vlfors.chainnews.causality.internal.application.analysis;

import java.util.List;
import java.util.Objects;

/** Immutable admission audit written before a Terra request is registered. */
public record ReviewAdmissionDecision(
        Outcome outcome, int priority, List<String> reasonCodes, String policyVersion, boolean auditMember) {
    public enum Outcome {
        PRIMARY,
        MECHANISM_DISCOVERY,
        RECALL_AUDIT,
        DEFER
    }

    public ReviewAdmissionDecision {
        Objects.requireNonNull(outcome, "outcome must not be null");
        if (priority < 0) throw new IllegalArgumentException("priority must not be negative");
        reasonCodes = List.copyOf(Objects.requireNonNull(reasonCodes, "reasonCodes must not be null"));
        if (reasonCodes.isEmpty()) throw new IllegalArgumentException("reasonCodes must not be empty");
        if (policyVersion == null || policyVersion.isBlank())
            throw new IllegalArgumentException("policyVersion is required");
        if (outcome == Outcome.RECALL_AUDIT && !auditMember) throw new IllegalArgumentException("audit must be marked");
    }

    public boolean admitted() {
        return outcome != Outcome.DEFER;
    }
}
