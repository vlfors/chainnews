package dev.vlfors.chainnews.validation.acceptedrelations;

import java.time.Instant;
import java.util.Set;
import java.util.UUID;

/**
 * Safe projection header of one relation version. {@code supportScore} is a policy support score
 * ({@code scoreKind=POLICY_SUPPORT_SCORE}); there is deliberately no {@code confidence} field.
 */
public record EventRelationView(
        UUID relationId,
        long relationVersion,
        UUID hypothesisId,
        UUID sourceEventId,
        UUID targetEventId,
        String relationType,
        String status,
        UUID decisionId,
        long decisionVersion,
        UUID analysisId,
        double supportScore,
        String scoreKind,
        String scoringPolicyVersion,
        String decisionPolicyVersion,
        Instant validFrom,
        Instant validUntil,
        Long supersedesVersion,
        String evidenceLevel,
        Integer finalVerdictVersion,
        String mediation) {
    public static final String SCORE_KIND = "POLICY_SUPPORT_SCORE";

    public EventRelationView {
        mediation = mediation == null ? "UNKNOWN" : mediation;
        if (!Set.of("DIRECT", "MEDIATED", "UNKNOWN").contains(mediation)) {
            throw new IllegalArgumentException("unsupported mediation");
        }
    }

    public EventRelationView(
            UUID relationId,
            long relationVersion,
            UUID hypothesisId,
            UUID sourceEventId,
            UUID targetEventId,
            String relationType,
            String status,
            UUID decisionId,
            long decisionVersion,
            UUID analysisId,
            double supportScore,
            String scoreKind,
            String scoringPolicyVersion,
            String decisionPolicyVersion,
            Instant validFrom,
            Instant validUntil,
            Long supersedesVersion) {
        this(
                relationId,
                relationVersion,
                hypothesisId,
                sourceEventId,
                targetEventId,
                relationType,
                status,
                decisionId,
                decisionVersion,
                analysisId,
                supportScore,
                scoreKind,
                scoringPolicyVersion,
                decisionPolicyVersion,
                validFrom,
                validUntil,
                supersedesVersion,
                null,
                null,
                "UNKNOWN");
    }

    public EventRelationView(
            UUID relationId,
            long relationVersion,
            UUID hypothesisId,
            UUID sourceEventId,
            UUID targetEventId,
            String relationType,
            String status,
            UUID decisionId,
            long decisionVersion,
            UUID analysisId,
            double supportScore,
            String scoreKind,
            String scoringPolicyVersion,
            String decisionPolicyVersion,
            Instant validFrom,
            Instant validUntil,
            Long supersedesVersion,
            String evidenceLevel,
            Integer finalVerdictVersion) {
        this(
                relationId,
                relationVersion,
                hypothesisId,
                sourceEventId,
                targetEventId,
                relationType,
                status,
                decisionId,
                decisionVersion,
                analysisId,
                supportScore,
                scoreKind,
                scoringPolicyVersion,
                decisionPolicyVersion,
                validFrom,
                validUntil,
                supersedesVersion,
                evidenceLevel,
                finalVerdictVersion,
                "UNKNOWN");
    }
}
