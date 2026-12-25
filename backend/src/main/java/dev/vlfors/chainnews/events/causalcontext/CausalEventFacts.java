package dev.vlfors.chainnews.events.causalcontext;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Canonical Event facts exactly as they were at {@code eventFactsVersion}.
 * Enumerations are carried by name; consumers validate them against their own closed catalogs.
 */
public record CausalEventFacts(
        UUID eventId,
        long eventFactsVersion,
        String factsFingerprint,
        String eventType,
        Instant timeStart,
        Instant timeEndExclusive,
        String timeGranularity,
        String lifecycleStatus,
        List<CausalEventEntity> entities,
        String temporalKind,
        Instant observationTime,
        String relativeOrder,
        String temporalProvenance) {
    public CausalEventFacts(
            UUID eventId,
            long eventFactsVersion,
            String factsFingerprint,
            String eventType,
            Instant timeStart,
            Instant timeEndExclusive,
            String timeGranularity,
            String lifecycleStatus,
            List<CausalEventEntity> entities) {
        this(
                eventId,
                eventFactsVersion,
                factsFingerprint,
                eventType,
                timeStart,
                timeEndExclusive,
                timeGranularity,
                lifecycleStatus,
                entities,
                null,
                null,
                null,
                null);
    }

    public CausalEventFacts {
        Objects.requireNonNull(eventId, "eventId must not be null");
        if (eventFactsVersion <= 0) throw new IllegalArgumentException("eventFactsVersion must be positive");
        Objects.requireNonNull(factsFingerprint, "factsFingerprint must not be null");
        Objects.requireNonNull(eventType, "eventType must not be null");
        Objects.requireNonNull(timeGranularity, "timeGranularity must not be null");
        Objects.requireNonNull(lifecycleStatus, "lifecycleStatus must not be null");
        entities = List.copyOf(Objects.requireNonNull(entities, "entities must not be null"));
    }
}
