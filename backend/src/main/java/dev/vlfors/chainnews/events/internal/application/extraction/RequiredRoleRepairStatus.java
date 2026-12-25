package dev.vlfors.chainnews.events.internal.application.extraction;

/** Outcome of the required-role repair for an article or one mention. */
public enum RequiredRoleRepairStatus {
    NOT_REQUIRED,
    APPLIED,
    NO_EVIDENCE,
    INVALID_RESPONSE,
    PROVIDER_FAILED
}
