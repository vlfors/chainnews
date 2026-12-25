package dev.vlfors.chainnews.events.internal.application.extraction;

/**
 * Describes whether a valid event mention may proceed to canonical event
 * resolution.
 */
public enum MentionDisposition {

    /** Persist the mention and pass it to event resolution. */
    RESOLVE,

    /** Persist the mention for audit without passing it to event resolution. */
    RETAIN_ONLY
}
