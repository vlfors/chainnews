package dev.vlfors.chainnews.validation.internal.domain;

import java.util.Objects;
import java.util.UUID;

/**
 * Business identity {@code (source, target, family)} of a directed hypothesis. Direction matters
 * and the hypothesis id is a deterministic function of the identity, so online registration,
 * bootstrap and concurrent get-or-create agree on one id.
 */
public record HypothesisIdentity(UUID sourceEventId, UUID targetEventId, RelationFamily relationFamily) {
    private static final UUID NAMESPACE = UUID.fromString("5b1f6a0e-3c2d-4e8f-9a71-2d4c6b8e0f13");

    public HypothesisIdentity {
        Objects.requireNonNull(sourceEventId, "sourceEventId must not be null");
        Objects.requireNonNull(targetEventId, "targetEventId must not be null");
        Objects.requireNonNull(relationFamily, "relationFamily must not be null");
        if (sourceEventId.equals(targetEventId)) throw new IllegalArgumentException("source equals target");
    }

    public static HypothesisIdentity influence(UUID sourceEventId, UUID targetEventId) {
        return new HypothesisIdentity(sourceEventId, targetEventId, RelationFamily.INFLUENCE);
    }

    public UUID hypothesisId() {
        return ValidationFingerprint.uuidV5(
                NAMESPACE, "relation-hypothesis-v1|" + sourceEventId + "|" + targetEventId + "|" + relationFamily);
    }
}
