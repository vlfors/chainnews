package dev.vlfors.chainnews.causality.internal.domain;

import java.util.Objects;
import java.util.UUID;

/** One selected candidate pair of a target-group as fixed by the manifest. */
public record GroupPair(
        UUID candidateId,
        long lifecycleVersion,
        String evaluationFingerprint,
        UUID sourceEventId,
        int rank,
        long sourceFactsVersion,
        long sourceMembershipVersion,
        boolean impactExposure) {
    public GroupPair(
            UUID candidateId,
            long lifecycleVersion,
            String evaluationFingerprint,
            UUID sourceEventId,
            int rank,
            long sourceFactsVersion,
            long sourceMembershipVersion) {
        this(
                candidateId,
                lifecycleVersion,
                evaluationFingerprint,
                sourceEventId,
                rank,
                sourceFactsVersion,
                sourceMembershipVersion,
                false);
    }

    public GroupPair {
        Objects.requireNonNull(candidateId, "candidateId must not be null");
        Objects.requireNonNull(sourceEventId, "sourceEventId must not be null");
        CausalFingerprint.require(evaluationFingerprint, "evaluationFingerprint");
        if (lifecycleVersion <= 0 || rank <= 0 || sourceFactsVersion <= 0 || sourceMembershipVersion < 0) {
            throw new IllegalArgumentException("invalid group pair versions");
        }
    }
}
