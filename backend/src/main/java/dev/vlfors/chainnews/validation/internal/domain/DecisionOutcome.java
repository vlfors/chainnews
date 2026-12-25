package dev.vlfors.chainnews.validation.internal.domain;

/** {@code DEFER} is not {@code REJECT}: it never changes an active relation. */
public enum DecisionOutcome {
    ACCEPT,
    REJECT,
    DEFER
}
