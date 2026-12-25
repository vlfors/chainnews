package dev.vlfors.chainnews.events.internal.application.resolution.verification;

/** Aggregate status of one canonical Event candidate. */
public enum CandidateEvaluationStatus {
    ADMISSIBLE,
    REJECTED,
    UNKNOWN,
    INCONSISTENT
}
