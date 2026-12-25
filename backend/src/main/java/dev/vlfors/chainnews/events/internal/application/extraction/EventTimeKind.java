package dev.vlfors.chainnews.events.internal.application.extraction;

/**
 * Describes how precisely the source states an event time.
 */
public enum EventTimeKind {
    EXACT,
    APPROXIMATE,
    INTERVAL,
    UNKNOWN
}
