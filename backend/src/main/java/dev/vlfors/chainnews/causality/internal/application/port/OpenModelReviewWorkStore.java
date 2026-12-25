package dev.vlfors.chainnews.causality.internal.application.port;

import dev.vlfors.chainnews.causality.internal.application.analysis.ModelReviewVerdict;
import dev.vlfors.chainnews.causality.internal.application.analysis.OpenModelAdjudication;
import dev.vlfors.chainnews.causality.internal.application.analysis.OpenPendingModelReview;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

public interface OpenModelReviewWorkStore {
    default int markBudgetBlocked(String reason, Instant now) {
        return 0;
    }

    default int resumeBudgetBlocked(Instant now) {
        return 0;
    }

    default void block(OpenPendingModelReview review, String reason, Instant now) {
        fail(review, reason, now, Duration.ZERO, Integer.MAX_VALUE);
    }

    Optional<OpenPendingModelReview> claim(Instant now, Duration lease);

    void markProviderDispatched(OpenPendingModelReview review, Instant at);

    void complete(
            OpenPendingModelReview review,
            OpenModelAdjudication adjudication,
            boolean scheduleSol,
            OpenDecision decision,
            Instant at);

    void fail(OpenPendingModelReview review, String errorCode, Instant now, Duration retryDelay, int maxAttempts);

    default void fail(
            OpenPendingModelReview review,
            String errorCode,
            String errorStage,
            String safeDetail,
            Instant now,
            Duration retryDelay,
            int maxAttempts) {
        fail(review, errorCode, now, retryDelay, maxAttempts);
    }

    record OpenDecision(String outcome, String relationType, boolean publishable, String publicationReason) {}
}
