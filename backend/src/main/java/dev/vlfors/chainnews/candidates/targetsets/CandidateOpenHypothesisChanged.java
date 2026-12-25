package dev.vlfors.chainnews.candidates.targetsets;

import dev.vlfors.chainnews.events.causalendpoints.CausalEndpointReference;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

/** Endpoint-based candidate selected by bounded discovery; it does not assert causality. */
public record CandidateOpenHypothesisChanged(
        UUID messageId,
        UUID candidateId,
        UUID bindingId,
        UUID propositionId,
        Status status,
        CausalEndpointReference source,
        CausalEndpointReference target,
        String evaluationFingerprint,
        long lifecycleVersion,
        String discoveryChannel,
        UUID correlationId,
        UUID causationId,
        Instant occurredAt,
        int schemaVersion) {
    public static final String EVENT_TYPE = "causal-candidate.open-hypothesis-changed";
    public static final String TOPIC = "causal-candidate.open-hypothesis-changed.v1";
    public static final int CURRENT_SCHEMA_VERSION = 1;
    public static final String EXPLICIT_PROPOSITION = "EXPLICIT_PROPOSITION";
    public static final String SEMANTIC = "SEMANTIC";
    public static final String IMPACT_EXPOSURE = "IMPACT_EXPOSURE";
    private static final Pattern SHA256 = Pattern.compile("^[0-9a-f]{64}$");

    public CandidateOpenHypothesisChanged {
        Objects.requireNonNull(messageId, "messageId must not be null");
        Objects.requireNonNull(candidateId, "candidateId must not be null");
        Objects.requireNonNull(bindingId, "bindingId must not be null");
        Objects.requireNonNull(propositionId, "propositionId must not be null");
        Objects.requireNonNull(status, "status must not be null");
        Objects.requireNonNull(source, "source must not be null");
        Objects.requireNonNull(target, "target must not be null");
        if (!SHA256.matcher(evaluationFingerprint).matches()) {
            throw new IllegalArgumentException("evaluationFingerprint must be SHA-256");
        }
        if (lifecycleVersion <= 0) throw new IllegalArgumentException("lifecycleVersion must be positive");
        if (!EXPLICIT_PROPOSITION.equals(discoveryChannel)
                && !SEMANTIC.equals(discoveryChannel)
                && !IMPACT_EXPOSURE.equals(discoveryChannel)) {
            throw new IllegalArgumentException("unsupported discoveryChannel");
        }
        Objects.requireNonNull(correlationId, "correlationId must not be null");
        Objects.requireNonNull(causationId, "causationId must not be null");
        Objects.requireNonNull(occurredAt, "occurredAt must not be null");
        if (schemaVersion != CURRENT_SCHEMA_VERSION) throw new IllegalArgumentException("unsupported schemaVersion");
    }

    public enum Status {
        ACTIVE,
        RETIRED
    }
}
