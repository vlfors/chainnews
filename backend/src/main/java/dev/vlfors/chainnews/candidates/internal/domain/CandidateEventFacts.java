package dev.vlfors.chainnews.candidates.internal.domain;

import dev.vlfors.chainnews.events.candidatefacts.TemporalEvidence;

import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

public record CandidateEventFacts(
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
        List<EntityFact> entities,
        Fingerprint fingerprint,
        TimeBasis timeBasis,
        TemporalEvidence temporal,
        String rawTypeLabel,
        String classificationState,
        long classificationVersion) {
    public CandidateEventFacts(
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
            List<EntityFact> entities) {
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
                TimeBasis.STATED);
    }

    /** REL-46: {@code timeBasis} {@code PUBLICATION_FALLBACK} — the week before the first article, not a stated time. */
    public CandidateEventFacts(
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
            List<EntityFact> entities,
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
                calculateFingerprint(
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
                        1),
                timeBasis,
                null,
                eventType == null ? "UNCLASSIFIED" : eventType.name(),
                eventType == null ? "UNCLASSIFIED" : "MAPPED",
                1);
    }

    /** REL-71: version 2 temporal evidence changes the fingerprint; version 1 does not. */
    public CandidateEventFacts(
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
            List<EntityFact> entities,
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
                calculateFingerprint(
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
                        1),
                timeBasis,
                temporal,
                eventType == null ? "UNCLASSIFIED" : eventType.name(),
                eventType == null ? "UNCLASSIFIED" : "MAPPED",
                1);
    }

    public CandidateEventFacts(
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
            List<EntityFact> entities,
            Fingerprint fingerprint) {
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
                fingerprint,
                TimeBasis.STATED,
                null,
                eventType == null ? "UNCLASSIFIED" : eventType.name(),
                eventType == null ? "UNCLASSIFIED" : "MAPPED",
                1);
    }

    public CandidateEventFacts(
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
            List<EntityFact> entities,
            Fingerprint fingerprint,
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
                fingerprint,
                timeBasis,
                temporal,
                eventType == null ? "UNCLASSIFIED" : eventType.name(),
                eventType == null ? "UNCLASSIFIED" : "MAPPED",
                1);
    }

    public CandidateEventFacts(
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
            List<EntityFact> entities,
            TimeBasis timeBasis,
            TemporalEvidence temporal,
            String rawTypeLabel,
            String classificationState,
            long classificationVersion) {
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
                calculateFingerprint(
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
                        rawTypeLabel,
                        classificationState,
                        classificationVersion),
                timeBasis,
                temporal,
                rawTypeLabel,
                classificationState,
                classificationVersion);
    }

    public boolean publicationFallbackTime() {
        return timeBasis == TimeBasis.PUBLICATION_FALLBACK;
    }

    public boolean unknownTimeEvidence() {
        return temporal != null
                && temporal.contractVersion() >= TemporalEvidence.VERSION
                && temporal.kind() != TemporalEvidence.Kind.STATED_INTERVAL;
    }

    public CandidateEventFacts {
        if (timeBasis == null) timeBasis = TimeBasis.STATED;
        if (temporal == null) {
            temporal = TemporalEvidence.legacy(timeBasis.name());
        }
        Objects.requireNonNull(eventId, "eventId must not be null");
        if (eventFactsVersion <= 0 || membershipVersion < 0 || snapshotVersion <= 0) {
            throw new IllegalArgumentException("invalid event versions");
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
        entities = List.copyOf(entities).stream().sorted(EntityFact.ORDER).toList();
        Objects.requireNonNull(fingerprint, "fingerprint must not be null");
    }

    private static Fingerprint calculateFingerprint(
            CandidateEventType type,
            Instant start,
            Instant end,
            TimeGranularity granularity,
            LifecycleStatus lifecycle,
            ConsistencyStatus consistency,
            IdentityStatus identity,
            List<EntityFact> entities,
            TimeBasis basis,
            TemporalEvidence temporal,
            String rawTypeLabel,
            String classificationState,
            long classificationVersion) {
        var canonicalEntities = List.copyOf(entities).stream()
                .sorted(EntityFact.ORDER)
                .map(EntityFact::canonicalValue)
                .collect(Collectors.joining(","));
        var suffix = temporal == null ? "" : temporal.fingerprintSuffix();
        return Fingerprint.sha256(String.join(
                        "|",
                        type == null ? classificationState + ":" + rawTypeLabel : type.name(),
                        String.valueOf(classificationVersion),
                        Objects.toString(start, ""),
                        Objects.toString(end, ""),
                        granularity.name(),
                        lifecycle.name(),
                        consistency.name(),
                        identity.name(),
                        canonicalEntities)
                + (basis == TimeBasis.PUBLICATION_FALLBACK ? "|basis=" + basis : "")
                + suffix);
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

    public enum CandidateEligibility {
        ELIGIBLE,
        NO_CANONICAL_ENTITY
    }

    /**
     * Candidate eligibility is deliberately narrower than the event-wide identity status.
     * A contextual provisional entity must not hide already canonical anchors, while an
     * event without any canonical contract role still cannot enter relation search.
     */
    public CandidateEligibility candidateEligibility() {
        return entities.stream().anyMatch(entity -> !entity.provisional() && entity.recognized())
                ? CandidateEligibility.ELIGIBLE
                : CandidateEligibility.NO_CANONICAL_ENTITY;
    }

    /** {@code anchorGroupKey}: shared by issuer/security and fund/underlying entities (REL-31), else null. */
    public record EntityFact(
            UUID entityId,
            String policyKey,
            int keyVersion,
            String roleName,
            boolean provisional,
            String anchorGroupKey) {
        static final Comparator<EntityFact> ORDER = Comparator.comparing(
                        (EntityFact it) -> it.entityId().toString())
                .thenComparing(EntityFact::roleName)
                .thenComparing(EntityFact::policyKey)
                .thenComparingInt(EntityFact::keyVersion)
                .thenComparing(EntityFact::provisional);

        public EntityFact(
                UUID entityId, String policyKey, int keyVersion, CandidateEntityRole role, boolean provisional) {
            this(entityId, policyKey, keyVersion, role.name(), provisional, null);
        }

        public EntityFact(UUID entityId, String policyKey, int keyVersion, String roleName, boolean provisional) {
            this(entityId, policyKey, keyVersion, roleName, provisional, null);
        }

        public EntityFact {
            Objects.requireNonNull(entityId, "entityId must not be null");
            Objects.requireNonNull(policyKey, "policyKey must not be null");
            policyKey = policyKey.strip();
            if (policyKey.isEmpty() || keyVersion <= 0)
                throw new IllegalArgumentException("invalid entity policy identity");
            Objects.requireNonNull(roleName, "roleName must not be null");
            roleName = roleName.strip();
            if (roleName.isEmpty()) throw new IllegalArgumentException("roleName must not be blank");
            anchorGroupKey = anchorGroupKey == null || anchorGroupKey.isBlank() ? null : anchorGroupKey.strip();
        }

        public Optional<CandidateEntityRole> recognizedRole() {
            return CandidateEntityRole.parse(roleName);
        }

        public boolean recognized() {
            return recognizedRole().isPresent();
        }

        String canonicalValue() {
            return entityId + ":" + keyVersion + ":" + policyKey + ":" + roleName + ":" + provisional
                    + (anchorGroupKey == null ? "" : ":g=" + anchorGroupKey);
        }
    }
}
