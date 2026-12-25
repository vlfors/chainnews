package dev.vlfors.chainnews.causality.internal.application.analysis;

import dev.vlfors.chainnews.causality.analysisresults.OpenAssessmentVerification;
import dev.vlfors.chainnews.causality.analysisresults.PropositionAwareDossier;
import dev.vlfors.chainnews.causality.internal.domain.CausalAssessment;
import dev.vlfors.chainnews.causality.internal.domain.CausalModelTier;

import java.util.Objects;
import java.util.UUID;

public record OpenPendingModelReview(
        UUID reviewId,
        UUID analysisId,
        CausalModelTier tier,
        int attemptCount,
        UUID claimToken,
        PropositionAwareDossier dossier,
        CausalAssessment lunaAssessment,
        OpenAssessmentVerification verification,
        ModelReviewVerdict previousReview,
        boolean inputCurrent) {
    public OpenPendingModelReview {
        Objects.requireNonNull(reviewId);
        Objects.requireNonNull(analysisId);
        Objects.requireNonNull(tier);
        Objects.requireNonNull(claimToken);
        Objects.requireNonNull(dossier);
        Objects.requireNonNull(lunaAssessment);
        Objects.requireNonNull(verification);
        if (tier == CausalModelTier.LUNA) throw new IllegalArgumentException("Luna is not an open reviewer");
        if ((tier == CausalModelTier.SOL) != (previousReview != null)) {
            throw new IllegalArgumentException("only Sol receives a previous Terra review");
        }
    }
}
