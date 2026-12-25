package dev.vlfors.chainnews.events.internal.application.resolution.decision;

/** Final resolution action selected before transactional persistence. */
public enum EventResolutionOutcome {
    ATTACH_EXISTING,
    CREATE_NEW,
    DEFER_AMBIGUOUS
}
