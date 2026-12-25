package dev.vlfors.chainnews.validation.internal.domain;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * History of an authoritative canonical Event identity reconciliation: the old hypothesis keeps its
 * identity and the new canonical pair gets its own hypothesis; nothing is reassigned in place.
 */
public record HypothesisReconciliation(
        UUID reconciliationId,
        UUID oldHypothesisId,
        UUID newHypothesisId,
        String reason,
        long upstreamEventVersion,
        Instant reconciledAt) {
    private static final UUID NAMESPACE = UUID.fromString("c3a8e1f2-6b4d-4c9a-8e7f-1a2b3c4d5e6f");

    public HypothesisReconciliation {
        Objects.requireNonNull(oldHypothesisId, "oldHypothesisId must not be null");
        Objects.requireNonNull(newHypothesisId, "newHypothesisId must not be null");
        if (oldHypothesisId.equals(newHypothesisId)) throw new IllegalArgumentException("identity did not change");
        Objects.requireNonNull(reason, "reason must not be null");
        if (upstreamEventVersion <= 0) throw new IllegalArgumentException("upstream event version must be positive");
        Objects.requireNonNull(reconciledAt, "reconciledAt must not be null");
        if (reconciliationId == null) reconciliationId = idOf(oldHypothesisId, newHypothesisId, upstreamEventVersion);
    }

    public static UUID idOf(UUID oldHypothesisId, UUID newHypothesisId, long upstreamEventVersion) {
        return ValidationFingerprint.uuidV5(
                NAMESPACE,
                "hypothesis-reconciliation-v1|" + oldHypothesisId + "|" + newHypothesisId + "|" + upstreamEventVersion);
    }
}
