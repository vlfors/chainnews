package dev.vlfors.chainnews.validation.internal.domain;

import java.util.Objects;

/**
 * Bounded aggregation of verified features. {@code supportScore} is a policy support score
 * ({@link #SCORE_KIND}), not a probability or model confidence, and never the sole acceptance
 * condition. {@code evidenceDiversityComponent} is a publisher diversity proxy, not independence.
 */
public record DecisionSupportProfile(
        double temporalComponent,
        double mechanismComponent,
        double supportingEvidenceComponent,
        double evidenceDiversityComponent,
        double qualityComponent,
        double counterEvidenceRisk,
        double alternativeCauseRisk,
        double supportScore,
        String scoringPolicyVersion) {
    public static final String SCORE_KIND = "POLICY_SUPPORT_SCORE";

    public DecisionSupportProfile {
        for (var value : new double[] {
            temporalComponent,
            mechanismComponent,
            supportingEvidenceComponent,
            evidenceDiversityComponent,
            qualityComponent,
            counterEvidenceRisk,
            alternativeCauseRisk,
            supportScore
        }) {
            requireUnit(value);
        }
        Objects.requireNonNull(scoringPolicyVersion, "scoringPolicyVersion must not be null");
    }

    public static double requireUnit(double value) {
        if (!Double.isFinite(value) || value < 0 || value > 1) {
            throw new IllegalArgumentException("score components must be finite and within [0,1]");
        }
        return value;
    }
}
