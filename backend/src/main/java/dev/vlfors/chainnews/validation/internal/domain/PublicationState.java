package dev.vlfors.chainnews.validation.internal.domain;

/** Publication authority is independent from reviewer meaning and scheduling. */
public enum PublicationState {
    SHADOW,
    ELIGIBLE,
    ACTIVE,
    REVOKED
}
