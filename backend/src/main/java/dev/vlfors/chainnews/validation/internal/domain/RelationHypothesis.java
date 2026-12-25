package dev.vlfors.chainnews.validation.internal.domain;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Stable directed hypothesis, independent of any candidate run. {@code latestDecisionVersion} and
 * {@code latestTargetGeneration} order decisions; identity never changes.
 */
public record RelationHypothesis(
        UUID hypothesisId,
        HypothesisIdentity identity,
        HypothesisStatus status,
        long revision,
        UUID latestDecisionId,
        long latestDecisionVersion,
        long latestTargetGeneration,
        long latestMaterialGeneration,
        Instant createdAt,
        Instant updatedAt) {
    public RelationHypothesis(
            UUID hypothesisId,
            HypothesisIdentity identity,
            HypothesisStatus status,
            long revision,
            UUID latestDecisionId,
            long latestDecisionVersion,
            long latestTargetGeneration,
            Instant createdAt,
            Instant updatedAt) {
        this(
                hypothesisId,
                identity,
                status,
                revision,
                latestDecisionId,
                latestDecisionVersion,
                latestTargetGeneration,
                latestTargetGeneration,
                createdAt,
                updatedAt);
    }

    public RelationHypothesis {
        Objects.requireNonNull(hypothesisId, "hypothesisId must not be null");
        Objects.requireNonNull(identity, "identity must not be null");
        Objects.requireNonNull(status, "status must not be null");
        if (!identity.hypothesisId().equals(hypothesisId)) {
            throw new IllegalArgumentException("hypothesisId does not match its identity");
        }
        if (revision <= 0 || latestDecisionVersion < 0 || latestTargetGeneration < 0 || latestMaterialGeneration < 0) {
            throw new IllegalArgumentException("invalid hypothesis versions");
        }
    }

    public long nextDecisionVersion() {
        return latestDecisionVersion + 1;
    }
}
