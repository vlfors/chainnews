package dev.vlfors.chainnews.validation.internal.domain;

/**
 * REL-59: why a final decision (ACCEPT or REJECT) of a hypothesis may be replaced by a newer analysis. Without
 * one of these the earlier decision stands: a repeated model call is not a reason to change the causal graph.
 */
public enum RevisionReason {
    /** The pair itself changed: source or target facts (time, type, participants), or a new explicit claim. */
    NEW_EVIDENCE,
    /** A material alternative cause now cites an event that the earlier analysis did not have. */
    ALTERNATIVES_CHANGED,
    /** Verification, scoring or decision policy, or the analysis contract, changed version. */
    RULES_CHANGED
}
