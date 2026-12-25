package dev.vlfors.chainnews.causality.internal.application.analysis;

import dev.vlfors.chainnews.causality.internal.domain.CausalModelReview;
import dev.vlfors.chainnews.causality.internal.domain.CausalModelTier;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** One leased, immutable review request plus the compact validation report shown to the judge. */
public record PendingModelReview(
        ModelReviewRequest request, String verificationReportJson, int attemptCount, CausalModelReview previousReview) {
    public PendingModelReview {
        Objects.requireNonNull(request, "request must not be null");
        if (request.nextTier() == CausalModelTier.LUNA) {
            throw new IllegalArgumentException("only Terra or Sol reviews may be queued");
        }
        if (verificationReportJson == null || verificationReportJson.isBlank()) {
            throw new IllegalArgumentException("verificationReportJson must not be blank");
        }
        if (attemptCount < 0) throw new IllegalArgumentException("attemptCount must not be negative");
        if (request.nextTier() == CausalModelTier.TERRA && previousReview != null) {
            throw new IllegalArgumentException("Terra does not have a preceding model review");
        }
        if (request.nextTier() == CausalModelTier.SOL && previousReview == null) {
            throw new IllegalArgumentException("Sol requires the persisted Terra review");
        }
    }

    public UUID requestId() {
        return request.requestId();
    }

    public List<String> escalationReasonCodes() {
        return request.escalationReasonCodes();
    }
}
