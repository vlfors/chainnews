package dev.vlfors.chainnews.events.internal.application.extraction;

/**
 * Describes how the source article presents an extracted event mention, not
 * whether the event is objectively true.
 */
public enum EventModality {

    /** The article presents the event as already completed. */
    OCCURRED,

    /** The article presents the event as started and still in progress. */
    ONGOING,

    /** The article presents the event as intended or scheduled for the future. */
    PLANNED,

    /** The article presents the event as possible, conditional, or unconfirmed. */
    POSSIBLE,

    /** The article or a quoted source explicitly denies that the event occurred. */
    DENIED
}
