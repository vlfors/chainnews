package dev.vlfors.chainnews.causality.internal.application.port;

import dev.vlfors.chainnews.causality.internal.application.analysis.ModelReviewRequest;
import dev.vlfors.chainnews.causality.internal.domain.CausalModelReview;

import java.util.UUID;

/** Notification after an immutable semantic review has been recorded. */
public interface CausalModelReviewPublisher {
    void completed(UUID persistedReviewId, ModelReviewRequest request, CausalModelReview review);

    /** Terra could not decide and Sol is queued: visible to the graph, never a decision for validation. */
    void pendingSol(UUID persistedReviewId, ModelReviewRequest request, CausalModelReview review);
}
