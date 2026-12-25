package dev.vlfors.chainnews.graph.internal.application.projection;

import java.time.Instant;
import java.util.Set;
import java.util.UUID;

/** Authoritative safe header of one accepted relation version. */
public record RelationProjection(
        UUID relationId,
        long relationVersion,
        UUID sourceEventId,
        UUID targetEventId,
        String relationType,
        String status,
        UUID decisionId,
        long decisionVersion,
        double supportScore,
        String scoreKind,
        String decisionPolicyVersion,
        Instant validFrom,
        String fingerprint,
        String evidenceLevel,
        Integer finalVerdictVersion,
        String mediation) {
    public RelationProjection(
            UUID relationId,
            long relationVersion,
            UUID sourceEventId,
            UUID targetEventId,
            String relationType,
            String status,
            UUID decisionId,
            long decisionVersion,
            double supportScore,
            String scoreKind,
            String decisionPolicyVersion,
            Instant validFrom,
            String fingerprint) {
        this(
                relationId,
                relationVersion,
                sourceEventId,
                targetEventId,
                relationType,
                status,
                decisionId,
                decisionVersion,
                supportScore,
                scoreKind,
                decisionPolicyVersion,
                validFrom,
                fingerprint,
                null,
                null,
                "UNKNOWN");
    }

    public RelationProjection(
            UUID relationId,
            long relationVersion,
            UUID sourceEventId,
            UUID targetEventId,
            String relationType,
            String status,
            UUID decisionId,
            long decisionVersion,
            double supportScore,
            String scoreKind,
            String decisionPolicyVersion,
            Instant validFrom,
            String fingerprint,
            String evidenceLevel,
            Integer finalVerdictVersion) {
        this(
                relationId,
                relationVersion,
                sourceEventId,
                targetEventId,
                relationType,
                status,
                decisionId,
                decisionVersion,
                supportScore,
                scoreKind,
                decisionPolicyVersion,
                validFrom,
                fingerprint,
                evidenceLevel,
                finalVerdictVersion,
                "UNKNOWN");
    }

    public RelationProjection {
        if (relationVersion <= 0 || decisionVersion <= 0) throw new IllegalArgumentException("invalid versions");
        if (sourceEventId.equals(targetEventId)) throw new IllegalArgumentException("source equals target");
        if (!"POLICY_SUPPORT_SCORE".equals(scoreKind)) throw new IllegalArgumentException("unsupported score kind");
        mediation = mediation == null ? "UNKNOWN" : mediation;
        if (!Set.of("DIRECT", "MEDIATED", "UNKNOWN").contains(mediation)) {
            throw new IllegalArgumentException("unsupported mediation");
        }
    }

    public boolean active() {
        return "ACTIVE".equals(status);
    }
}
