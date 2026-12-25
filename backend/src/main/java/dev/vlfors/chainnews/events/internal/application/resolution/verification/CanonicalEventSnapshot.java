package dev.vlfors.chainnews.events.internal.application.resolution.verification;

import dev.vlfors.chainnews.events.internal.application.extraction.EventType;
import dev.vlfors.chainnews.events.internal.application.resolution.time.NormalizedEventTime;

import java.util.Objects;
import java.util.UUID;

/** Immutable canonical Event state read for one resolution attempt. */
public record CanonicalEventSnapshot(
        UUID eventId,
        EventType eventType,
        NormalizedEventTime time,
        ConfirmedIdentityFacts identities,
        long membershipVersion,
        EventConsistencyStatus consistencyStatus,
        EventLifecycleStatus lifecycle,
        String rawTypeLabel,
        String classificationState,
        long classificationVersion) {

    public CanonicalEventSnapshot {
        Objects.requireNonNull(eventId, "eventId must not be null");
        Objects.requireNonNull(time, "time must not be null");
        Objects.requireNonNull(identities, "identities must not be null");
        if (membershipVersion < 0) {
            throw new IllegalArgumentException("membershipVersion must not be negative");
        }
        Objects.requireNonNull(consistencyStatus, "consistencyStatus must not be null");
        Objects.requireNonNull(lifecycle, "lifecycle must not be null");
        rawTypeLabel = rawTypeLabel == null && eventType != null ? eventType.name() : rawTypeLabel;
        rawTypeLabel = Objects.requireNonNull(rawTypeLabel, "rawTypeLabel must not be null")
                .strip();
        classificationState = Objects.requireNonNull(classificationState, "classificationState must not be null")
                .strip();
        if (rawTypeLabel.isEmpty()
                || classificationState.isEmpty()
                || classificationVersion <= 0
                || (eventType != null) != "MAPPED".equals(classificationState)) {
            throw new IllegalArgumentException("invalid classification metadata");
        }
    }

    public CanonicalEventSnapshot(
            UUID eventId,
            EventType eventType,
            NormalizedEventTime time,
            ConfirmedIdentityFacts identities,
            long membershipVersion,
            EventConsistencyStatus consistencyStatus,
            EventLifecycleStatus lifecycle) {
        this(
                eventId,
                eventType,
                time,
                identities,
                membershipVersion,
                consistencyStatus,
                lifecycle,
                eventType == null ? "UNCLASSIFIED" : eventType.name(),
                eventType == null ? "UNCLASSIFIED" : "MAPPED",
                1);
    }
}
