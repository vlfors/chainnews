package dev.vlfors.chainnews.causality.internal.application.analysis;

import dev.vlfors.chainnews.causality.internal.domain.CausalModelRelationType;
import dev.vlfors.chainnews.causality.internal.domain.CausalModelReviewOutcome;

import java.util.List;
import java.util.Objects;

/** Sends a review to Sol only when the recorded Terra verdict contradicts Luna. */
public final class SolArbitrationPolicy {
    public static final String VERSION = "sol-arbitration-v2-conflict-only";
    public static final String MATERIAL_COUNTER_EVIDENCE = "MATERIAL_COUNTER_EVIDENCE";
    public static final String PUBLICATION_REQUEST = "PUBLICATION_REQUEST";
    public static final String HIGH_RISK_REQUEST = "HIGH_RISK_REQUEST";
    public static final String MANUAL_REVIEW_REQUEST = "MANUAL_REVIEW_REQUEST";
    private final CausalModelEscalationPolicy conflictPolicy = new CausalModelEscalationPolicy();

    public record Input(
            CausalModelReviewOutcome terraOutcome,
            CausalModelRelationType terraType,
            String lunaConclusion,
            String lunaRecommendedType,
            boolean materialCounterEvidence,
            ReviewRiskRequest risk,
            boolean quotaAvailable) {}

    public SolArbitrationDecision decide(Input input) {
        Objects.requireNonNull(input, "input must not be null");
        var reasons = conflictPolicy.terraConflicts(
                input.terraOutcome(), input.terraType(), input.lunaConclusion(), input.lunaRecommendedType());
        if (input.risk() != null && input.risk().manualReviewRequested()) {
            return new SolArbitrationDecision(
                    SolArbitrationDecision.Outcome.MANUAL_REVIEW, List.of(MANUAL_REVIEW_REQUEST), VERSION);
        }
        if (reasons.isEmpty())
            return new SolArbitrationDecision(
                    SolArbitrationDecision.Outcome.DEFER, List.of("NO_TERRA_LUNA_CONFLICT"), VERSION);
        if (!input.quotaAvailable())
            return new SolArbitrationDecision(
                    SolArbitrationDecision.Outcome.PENDING_BUDGET, List.of("SOL_QUOTA_EXHAUSTED"), VERSION);
        return new SolArbitrationDecision(SolArbitrationDecision.Outcome.ARBITRATE, reasons, VERSION);
    }
}
