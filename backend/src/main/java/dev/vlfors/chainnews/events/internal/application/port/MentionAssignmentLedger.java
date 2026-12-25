package dev.vlfors.chainnews.events.internal.application.port;

import dev.vlfors.chainnews.events.assignments.EventMentionAssignment;
import dev.vlfors.chainnews.events.internal.application.assignment.MentionAssignmentChange;

/** Append-only assignment history and transactional outbox boundary. */
public interface MentionAssignmentLedger {
    Result record(MentionAssignmentChange change);

    record Result(EventMentionAssignment assignment, boolean changed) {}
}
