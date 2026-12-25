package dev.vlfors.chainnews.events.assignments;

/** Semantic state of the current mention-to-Event assignment. */
public enum EventAssignmentState {
    ASSIGNED,
    UNASSIGNED,
    TECHNICAL_BLOCKED
}
