package dev.vlfors.chainnews.causality.internal.domain;

/** Final semantic result of one LLM review; technical blocking is decided by code. */
public enum CausalModelReviewOutcome {
    LLM_ACCEPT,
    LLM_REJECT,
    LLM_UNRESOLVED,
    TECHNICAL_BLOCKED
}
