package dev.vlfors.chainnews.validation.internal.application.scoring;

import dev.vlfors.chainnews.validation.internal.application.verification.AssessmentVerifier;
import dev.vlfors.chainnews.validation.internal.domain.DecisionSupportProfile;
import dev.vlfors.chainnews.validation.internal.domain.VerificationReport;

/**
 * Deterministic formula {@code causal-support-score-v1}. It aggregates verified features into a
 * bounded policy support score; it is not a probability and never decides on its own.
 */
public final class SupportScorer {
    public static final String VERSION = "causal-support-score-v1";

    private static final double TEMPORAL_WEIGHT = 0.20;
    private static final double MECHANISM_WEIGHT = 0.30;
    private static final double SUPPORTING_EVIDENCE_WEIGHT = 0.20;
    private static final double EVIDENCE_DIVERSITY_WEIGHT = 0.10;
    private static final double QUALITY_WEIGHT = 0.20;
    private static final double COUNTER_EVIDENCE_PENALTY = 0.20;
    private static final double ALTERNATIVE_CAUSE_PENALTY = 0.15;

    private static final int PUBLISHERS_FOR_FULL_DIVERSITY = 2;
    private static final double DEGRADED_QUALITY_COMPONENT = 0.5;

    public DecisionSupportProfile score(VerificationReport report) {
        var facts = report.facts();
        var refs = report.evidenceRefs();
        var temporal = report.temporalOutcome().component();
        var mechanism = facts.steps().isEmpty()
                ? 0.0
                : facts.steps().stream()
                        .mapToDouble(VerificationReport.StepSupport::component)
                        .average()
                        .orElse(0);
        var supporting = refs.stream()
                .filter(ref -> ref.resolved() && ref.supports())
                .mapToDouble(ref -> ref.strength().weight())
                .max()
                .orElse(0);
        var publisherCount = AssessmentVerifier.supportingPublishers(refs).size();
        var diversity = Math.min(1.0, publisherCount / (double) PUBLISHERS_FOR_FULL_DIVERSITY);
        var quality = facts.qualityStatus() == null
                ? 0.0
                : switch (facts.qualityStatus()) {
                    case "PASSED", "DETERMINISTIC" -> 1.0;
                    case "DEGRADED" -> DEGRADED_QUALITY_COMPONENT;
                    default -> 0.0;
                };
        var counter = refs.stream()
                .filter(ref -> ref.resolved() && ref.counter())
                .mapToDouble(ref -> ref.strength().weight())
                .max()
                .orElse(0);
        var alternative = facts.alternatives().stream()
                .mapToDouble(VerificationReport.AlternativePlausibility::risk)
                .max()
                .orElse(0);
        var score = TEMPORAL_WEIGHT * temporal
                + MECHANISM_WEIGHT * mechanism
                + SUPPORTING_EVIDENCE_WEIGHT * supporting
                + EVIDENCE_DIVERSITY_WEIGHT * diversity
                + QUALITY_WEIGHT * quality
                - COUNTER_EVIDENCE_PENALTY * counter
                - ALTERNATIVE_CAUSE_PENALTY * alternative;
        return new DecisionSupportProfile(
                temporal, mechanism, supporting, diversity, quality, counter, alternative, clamp(score), VERSION);
    }

    static double clamp(double value) {
        if (!Double.isFinite(value)) throw new IllegalArgumentException("support score must be finite");
        return Math.max(0.0, Math.min(1.0, value));
    }
}
