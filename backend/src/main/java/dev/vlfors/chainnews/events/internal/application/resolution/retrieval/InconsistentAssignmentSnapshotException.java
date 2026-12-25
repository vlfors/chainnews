package dev.vlfors.chainnews.events.internal.application.resolution.retrieval;

import java.util.UUID;

/**
 * Signals that one grouping snapshot observed multiple versions of an Event.
 */
public final class InconsistentAssignmentSnapshotException extends RuntimeException {

    public InconsistentAssignmentSnapshotException(UUID eventId) {
        super("Candidate Event has inconsistent membership versions: " + eventId);
    }
}
