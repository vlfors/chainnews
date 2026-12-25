package dev.vlfors.chainnews.causality.internal.application.analysis;

/** Scheduling state is operational state, not a model verdict. */
public enum ReviewSchedulingState {
    NEW,
    READY,
    CLAIMED,
    COMPLETED,
    RETRY,
    FAILED,
    BUDGET_BLOCKED,
    SUPERSEDED
}
