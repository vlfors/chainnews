package dev.vlfors.chainnews.events.internal.application.resolution.verification;

import java.util.UUID;

/**
 * Retryable optimistic-concurrency conflict between retrieval and verification.
 */
public final class StaleCandidateSnapshotException extends RuntimeException {

    private final UUID eventId;
    private final long retrievedMembershipVersion;
    private final long currentMembershipVersion;

    public StaleCandidateSnapshotException(
            UUID eventId, long retrievedMembershipVersion, long currentMembershipVersion) {
        super("Candidate Event membership changed from "
                + retrievedMembershipVersion + " to "
                + currentMembershipVersion + ": " + eventId);
        this.eventId = eventId;
        this.retrievedMembershipVersion = retrievedMembershipVersion;
        this.currentMembershipVersion = currentMembershipVersion;
    }

    public UUID eventId() {
        return eventId;
    }

    public long retrievedMembershipVersion() {
        return retrievedMembershipVersion;
    }

    public long currentMembershipVersion() {
        return currentMembershipVersion;
    }
}
