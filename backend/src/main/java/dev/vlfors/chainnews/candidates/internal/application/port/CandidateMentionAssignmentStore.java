package dev.vlfors.chainnews.candidates.internal.application.port;

import dev.vlfors.chainnews.events.assignments.EventMentionAssignmentChanged;

import java.util.UUID;

/** Idempotent downstream projection of mention assignment changes. */
public interface CandidateMentionAssignmentStore {
    Outcome apply(UUID messageId, EventMentionAssignmentChanged change);

    enum Outcome {
        APPLIED,
        STALE,
        DUPLICATE
    }
}
