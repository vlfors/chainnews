package dev.vlfors.chainnews.validation.internal.domain;

/** Versioned, closed reason vocabulary of validation; never free text. */
public enum ReasonCode {
    ACCEPTED_CONTRIBUTION_SUPPORTED,
    ASSESSMENT_CONTRACT_UNSUPPORTED,
    ANALYSIS_DETAIL_MISMATCH,
    /** Foreign catalog evidence was assigned a non-mechanism role; reviewable, but never auto-acceptable. */
    FOREIGN_EVIDENCE_ROLE_MISMATCH,
    STALE_ANALYSIS_GENERATION,
    EVIDENCE_MISSING,
    EVIDENCE_FINGERPRINT_MISMATCH,
    EVIDENCE_TARGET_MISMATCH,
    EVIDENCE_BASELINE_NOT_STRICT,
    TEMPORAL_CONFIRMED,
    TEMPORAL_INDETERMINATE,
    TEMPORAL_INCOMPATIBLE,
    TEMPORAL_ASSESSMENT_MISMATCH,
    MECHANISM_EMPTY,
    MECHANISM_BROKEN,
    MECHANISM_CYCLE,
    /** Activating the directed pair would close a cycle through already active causal relations. */
    GRAPH_CYCLE_DETECTED,
    MECHANISM_NOT_FULLY_GROUNDED,
    MECHANISM_EVIDENCE_MISMATCH,
    COUNTER_EVIDENCE_MATERIAL,
    ALTERNATIVE_CAUSE_MATERIAL,
    BLOCKING_UNCERTAINTY,
    CAUSES_REQUIRES_REVIEW,
    UNDETERMINED_REQUIRES_REVIEW,
    INSUFFICIENT_EVIDENCE,
    MISSING_GROUNDED_CONTEXT,
    NO_PAIR_SPECIFIC_SIGNAL,
    UNRESOLVED_ENDPOINT,
    SELF_PAIR,
    COUNTER_EVIDENCE_NOT_FOUND,
    CONTESTED,
    IMPLAUSIBLE,
    // Extensions of the minimal set: every DEFER rule has its own stable code.
    QUALITY_DEGRADED,
    RECOMMENDED_TYPE_MISSING,
    RELATION_CLAIM_MISSING,
    UNKNOWN_UPSTREAM_CODE,
    ALTERNATIVE_CAUSE_UNKNOWN,
    ALTERNATIVE_CAUSE_LOWER,
    IDENTITY_VIOLATION,
    LLM_ACCEPTED,
    LLM_REJECTED,
    LLM_UNRESOLVED,
    /** REL-56: a model accept without an explicit relation claim or a grounded mechanism stays DEFER. */
    LLM_ACCEPT_UNGROUNDED,
    /** REL-56: a model accept cannot override an earlier model reject of the hypothesis without new claim evidence. */
    LLM_ACCEPT_AFTER_MODEL_REJECT,
    /**
     * REL-55: the target is an aggregate over a period (≥ 3 days) and the source starts in its second half, so it
     * cannot explain the movement that happened before it («Solana fell 26% over 30 days» after a late outflow).
     */
    LATE_SOURCE_FOR_AGGREGATE_TARGET,
    /**
     * REL-53: neither the dates (source strictly before target) nor an explicit article claim of this order
     * establish that A acted on B rather than B on A; a model accept stays DEFER.
     */
    DIRECTION_UNCERTAIN,
    /** causal-decision-v2: an explicit unhedged article claim fixes the order the dates cannot prove. */
    TEMPORAL_ORDER_FROM_RELATION_CLAIM,
    /** REL-70: the final verdict's own direction is not FORWARD, so it does not activate. */
    FINAL_VERDICT_DIRECTION,
    /** REL-70: the final verdict's own evidence level is HYPOTHESIZED, so it does not activate. */
    FINAL_VERDICT_HYPOTHESIZED,
    /** REL-120: an open event type may be reviewed in shadow, but cannot activate a production edge. */
    UNRESOLVED_CLASSIFICATION
}
