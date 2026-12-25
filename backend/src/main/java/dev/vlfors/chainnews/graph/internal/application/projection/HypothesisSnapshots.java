package dev.vlfors.chainnews.graph.internal.application.projection;

import dev.vlfors.chainnews.causality.modelreviews.CausalModelReviewExport;
import dev.vlfors.chainnews.graph.internal.application.port.GraphProjectionStore.ClaimQuote;
import dev.vlfors.chainnews.graph.internal.application.port.GraphProjectionStore.HypothesisProjection;
import dev.vlfors.chainnews.validation.hypotheses.RelationHypothesisExport;

import java.util.List;
import java.util.Objects;

/** Builds the one canonical hypothesis snapshot shared by the live consumer and rebuild. */
public final class HypothesisSnapshots {
    private HypothesisSnapshots() {}

    /**
     * Decision fields come from the hypothesis export. Review fields come from the latest review.
     * A missing review leaves the model properties empty and does not invent a policy tier.
     */
    public static HypothesisProjection assemble(
            RelationHypothesisExport.Item hypothesis, CausalModelReviewExport.Item review) {
        return assemble(hypothesis, review, List.of());
    }

    /** {@code claimQuotes}: the current article claims for {@code source → target}, possibly empty. */
    public static HypothesisProjection assemble(
            RelationHypothesisExport.Item hypothesis,
            CausalModelReviewExport.Item review,
            List<ClaimQuote> claimQuotes) {
        Objects.requireNonNull(hypothesis, "hypothesis");
        Objects.requireNonNull(claimQuotes, "claimQuotes");
        var pendingSol = review != null && review.pendingSol();
        return new HypothesisProjection(
                review == null ? null : review.reviewId(),
                hypothesis.hypothesisId(),
                hypothesis.candidateId(),
                hypothesis.sourceEventId(),
                hypothesis.targetEventId(),
                hypothesis.origin(),
                hypothesis.active(),
                hypothesis.hypothesisVersion(),
                hypothesis.inputFingerprint(),
                hypothesis.analysisConclusion(),
                pendingSol ? "PENDING_SOL" : hypothesis.status(),
                review == null ? null : review.outcome(),
                hypothesis.decisionOutcome(),
                hypothesis.recommendedRelationType(),
                hypothesis.acceptedRelationType(),
                review == null ? null : review.tier(),
                review == null ? null : review.model(),
                review == null ? null : review.confidence(),
                review == null ? 0 : review.reviewCount(),
                review == null ? List.of() : review.escalationReasonCodes(),
                review == null ? List.of() : review.decisionReasonCodes(),
                review == null ? List.of() : review.hardBlockCodes(),
                review == null ? null : review.reviewedAt(),
                claimQuotes);
    }
}
