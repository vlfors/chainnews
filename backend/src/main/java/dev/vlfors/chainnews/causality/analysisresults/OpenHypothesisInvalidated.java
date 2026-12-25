package dev.vlfors.chainnews.causality.analysisresults;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Durable notification that a previously publishable canonical Event pair is no longer current.
 * Validation owns relation revocation; causality only reports the invalidated pair and material revision.
 */
public record OpenHypothesisInvalidated(
        UUID messageId,
        UUID openHypothesisId,
        long hypothesisVersion,
        UUID sourceEventId,
        UUID targetEventId,
        Reason reason,
        UUID correlationId,
        UUID causationId,
        Instant occurredAt,
        int schemaVersion) {
    public static final String EVENT_TYPE = "causal-open-hypothesis.invalidated";
    public static final String TOPIC = "causal-open-hypothesis.invalidated.v1";
    public static final int CURRENT_SCHEMA_VERSION = 1;

    public OpenHypothesisInvalidated {
        Objects.requireNonNull(messageId, "messageId must not be null");
        Objects.requireNonNull(openHypothesisId, "openHypothesisId must not be null");
        if (hypothesisVersion <= 0) throw new IllegalArgumentException("hypothesisVersion must be positive");
        Objects.requireNonNull(sourceEventId, "sourceEventId must not be null");
        Objects.requireNonNull(targetEventId, "targetEventId must not be null");
        if (sourceEventId.equals(targetEventId)) throw new IllegalArgumentException("invalidated pair is self-pair");
        Objects.requireNonNull(reason, "reason must not be null");
        Objects.requireNonNull(correlationId, "correlationId must not be null");
        Objects.requireNonNull(causationId, "causationId must not be null");
        Objects.requireNonNull(occurredAt, "occurredAt must not be null");
        if (schemaVersion != CURRENT_SCHEMA_VERSION) throw new IllegalArgumentException("unsupported schemaVersion");
    }

    public enum Reason {
        MATERIAL_REBOUND,
        SELF_PAIR_COLLAPSED
    }
}
