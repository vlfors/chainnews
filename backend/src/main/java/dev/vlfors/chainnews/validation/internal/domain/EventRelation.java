package dev.vlfors.chainnews.validation.internal.domain;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** One version of the accepted relation of a hypothesis; PostgreSQL is its source of truth. */
public record EventRelation(
        UUID relationId,
        UUID hypothesisId,
        UUID sourceEventId,
        UUID targetEventId,
        RelationType relationType,
        RelationStatus status,
        long relationVersion,
        UUID decisionId,
        long decisionVersion,
        UUID analysisId,
        long targetGeneration,
        double supportScore,
        String scoringPolicyVersion,
        String decisionPolicyVersion,
        Instant validFrom,
        Instant validUntil,
        Long supersedesVersion) {
    private static final UUID NAMESPACE = UUID.fromString("9e2c4b7a-1f3d-4a6e-8b5c-7d0e2f4a6c81");

    public EventRelation {
        Objects.requireNonNull(relationId, "relationId must not be null");
        Objects.requireNonNull(hypothesisId, "hypothesisId must not be null");
        if (sourceEventId.equals(targetEventId)) throw new IllegalArgumentException("source equals target");
        Objects.requireNonNull(relationType, "relationType must not be null");
        Objects.requireNonNull(status, "status must not be null");
        if (relationVersion <= 0 || decisionVersion <= 0)
            throw new IllegalArgumentException("invalid relation versions");
        DecisionSupportProfile.requireUnit(supportScore);
        Objects.requireNonNull(validFrom, "validFrom must not be null");
        if ((status == RelationStatus.ACTIVE) != (validUntil == null)) {
            throw new IllegalArgumentException("only an active version is open-ended");
        }
    }

    /** One stable relation id per hypothesis across all of its versions. */
    public static UUID idOf(UUID hypothesisId) {
        return ValidationFingerprint.uuidV5(NAMESPACE, "event-relation-v1|" + hypothesisId);
    }
}
