package dev.vlfors.chainnews.validation.internal.domain;

/** Validation's transport-neutral view of operational review progress. */
public enum SchedulingState {
    NEW,
    READY,
    CLAIMED,
    COMPLETED,
    RETRY,
    FAILED,
    BUDGET_BLOCKED,
    SUPERSEDED
}
