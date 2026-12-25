package dev.vlfors.chainnews.causality.internal.application.port;

import dev.vlfors.chainnews.causality.internal.application.analysis.ModelReviewRequest;
import dev.vlfors.chainnews.causality.internal.application.analysis.ReviewAdmissionDecision;

/** Inbox and durable queue for requests emitted by validation after a semantic defer. */
public interface CausalModelReviewRequestStore {
    boolean register(ModelReviewRequest request, String verificationReportJson, boolean technicalBlocked);

    default boolean register(
            ModelReviewRequest request,
            String verificationReportJson,
            boolean technicalBlocked,
            ReviewAdmissionDecision admission) {
        return register(request, verificationReportJson, technicalBlocked);
    }
}
