package dev.vlfors.chainnews.causality.internal.application.analysis;

/**
 * Structural admission is deliberately narrower than a causal conclusion.  It answers only
 * whether a pair may be put in a model dossier; it must never be used as a semantic rejection.
 */
public enum StructuralEligibility {
    ELIGIBLE,
    DEFERRED_NO_GROUNDED_CONTEXT,
    PENDING_CONTEXT,
    BLOCKED_CONTRACT
}
