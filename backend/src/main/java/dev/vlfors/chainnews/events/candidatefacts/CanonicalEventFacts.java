package dev.vlfors.chainnews.events.candidatefacts;

import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Complete event-carried state used by Candidate Search and bootstrap.
 *
 * <p>{@code timeBasis} (REL-46, additive in schema v2): {@code STATED} — the time comes from the articles;
 * {@code PUBLICATION_FALLBACK} — the articles state no time and the interval is only the week before the first
 * publication. A fallback time may widen candidate search but must never order events for causality; a missing
 * value (older messages) means {@code STATED}.</p>
 */
public record CanonicalEventFacts(
        UUID eventId,
        long eventFactsVersion,
        long membershipVersion,
        long snapshotVersion,
        CandidateEventType eventType,
        Instant timeStart,
        Instant timeEndExclusive,
        TimeGranularity timeGranularity,
        LifecycleStatus lifecycleStatus,
        ConsistencyStatus consistencyStatus,
        IdentityStatus identityStatus,
        List<CandidateEventEntity> entities,
        TimeBasis timeBasis,
        TemporalEvidence temporal,
        String rawTypeLabel,
        String classificationState,
        long classificationVersion) {
    /** Facts whose time, if any, is stated by the articles. */
    public CanonicalEventFacts(
            UUID eventId,
            long eventFactsVersion,
            long membershipVersion,
            long snapshotVersion,
            CandidateEventType eventType,
            Instant timeStart,
            Instant timeEndExclusive,
            TimeGranularity timeGranularity,
            LifecycleStatus lifecycleStatus,
            ConsistencyStatus consistencyStatus,
            IdentityStatus identityStatus,
            List<CandidateEventEntity> entities) {
        this(
                eventId,
                eventFactsVersion,
                membershipVersion,
                snapshotVersion,
                eventType,
                timeStart,
                timeEndExclusive,
                timeGranularity,
                lifecycleStatus,
                consistencyStatus,
                identityStatus,
                entities,
                TimeBasis.STATED,
                null,
                eventType == null ? "UNCLASSIFIED" : eventType.name(),
                eventType == null ? "UNCLASSIFIED" : "MAPPED",
                1);
    }

    public CanonicalEventFacts(
            UUID eventId,
            long eventFactsVersion,
            long membershipVersion,
            long snapshotVersion,
            CandidateEventType eventType,
            Instant timeStart,
            Instant timeEndExclusive,
            TimeGranularity timeGranularity,
            LifecycleStatus lifecycleStatus,
            ConsistencyStatus consistencyStatus,
            IdentityStatus identityStatus,
            List<CandidateEventEntity> entities,
            TimeBasis timeBasis) {
        this(
                eventId,
                eventFactsVersion,
                membershipVersion,
                snapshotVersion,
                eventType,
                timeStart,
                timeEndExclusive,
                timeGranularity,
                lifecycleStatus,
                consistencyStatus,
                identityStatus,
                entities,
                timeBasis,
                null,
                eventType == null ? "UNCLASSIFIED" : eventType.name(),
                eventType == null ? "UNCLASSIFIED" : "MAPPED",
                1);
    }

    public CanonicalEventFacts(
            UUID eventId,
            long eventFactsVersion,
            long membershipVersion,
            long snapshotVersion,
            CandidateEventType eventType,
            Instant timeStart,
            Instant timeEndExclusive,
            TimeGranularity timeGranularity,
            LifecycleStatus lifecycleStatus,
            ConsistencyStatus consistencyStatus,
            IdentityStatus identityStatus,
            List<CandidateEventEntity> entities,
            TimeBasis timeBasis,
            TemporalEvidence temporal) {
        this(
                eventId,
                eventFactsVersion,
                membershipVersion,
                snapshotVersion,
                eventType,
                timeStart,
                timeEndExclusive,
                timeGranularity,
                lifecycleStatus,
                consistencyStatus,
                identityStatus,
                entities,
                timeBasis,
                temporal,
                eventType == null ? "UNCLASSIFIED" : eventType.name(),
                eventType == null ? "UNCLASSIFIED" : "MAPPED",
                1);
    }

    public CanonicalEventFacts {
        if (timeBasis == null) timeBasis = TimeBasis.STATED;
        if (temporal == null) temporal = TemporalEvidence.legacy(timeBasis);
        if (timeBasis == TimeBasis.PUBLICATION_FALLBACK && (timeStart == null || timeEndExclusive == null)) {
            throw new IllegalArgumentException("a publication fallback time must be bounded");
        }
        Objects.requireNonNull(eventId, "eventId must not be null");
        if (eventFactsVersion <= 0 || membershipVersion < 0 || snapshotVersion <= 0) {
            throw new IllegalArgumentException("facts/snapshot versions must be positive and membership non-negative");
        }
        rawTypeLabel = rawTypeLabel == null && eventType != null ? eventType.name() : rawTypeLabel;
        classificationState = classificationState == null && eventType != null ? "MAPPED" : classificationState;
        classificationVersion = classificationVersion <= 0 && eventType != null ? 1 : classificationVersion;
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
        Objects.requireNonNull(timeGranularity, "timeGranularity must not be null");
        Objects.requireNonNull(lifecycleStatus, "lifecycleStatus must not be null");
        Objects.requireNonNull(consistencyStatus, "consistencyStatus must not be null");
        Objects.requireNonNull(identityStatus, "identityStatus must not be null");
        if (timeStart != null && timeEndExclusive != null && !timeStart.isBefore(timeEndExclusive)) {
            throw new IllegalArgumentException("timeStart must precede timeEndExclusive");
        }
        entities = List.copyOf(Objects.requireNonNull(entities, "entities must not be null")).stream()
                .sorted(Comparator.comparing(
                                (CandidateEventEntity it) -> it.entityId().toString())
                        .thenComparing(CandidateEventEntity::role))
                .toList();
    }

    public boolean unresolvedClassification() {
        return eventType == null;
    }

    public String effectiveTypeLabel() {
        return eventType == null ? classificationState + ":" + rawTypeLabel : eventType.name();
    }

    public enum TimeGranularity {
        INSTANT,
        DAY,
        MONTH,
        YEAR,
        UNKNOWN
    }

    public enum LifecycleStatus {
        PLANNED,
        ONGOING,
        OCCURRED,
        UNKNOWN
    }

    public enum ConsistencyStatus {
        CONSISTENT,
        INCONSISTENT
    }

    public enum IdentityStatus {
        CONFIRMED,
        PROVISIONAL
    }

    public enum TimeBasis {
        STATED,
        PUBLICATION_FALLBACK
    }
}
