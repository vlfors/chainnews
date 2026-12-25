package dev.vlfors.chainnews.events.graphprojection;

import java.time.Instant;
import java.util.UUID;

/** Notification header; graph loads detail through {@link EventGraphSnapshotReader}. */
public record EventGraphSnapshotChanged(
        UUID messageId,
        int schemaVersion,
        UUID eventId,
        long snapshotVersion,
        long eventFactsVersion,
        long membershipVersion,
        String snapshotFingerprint,
        ChangeKind changeKind,
        UUID correlationId,
        UUID causationId,
        Instant occurredAt) {
    public static final String EVENT_TYPE = "event-graph-snapshot.changed";
    public static final String TOPIC = EVENT_TYPE + ".v1";

    public enum ChangeKind {
        UPSERT,
        RETIRE
    }
}
