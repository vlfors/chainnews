package dev.vlfors.chainnews.causality.internal.adapter.management;

import dev.vlfors.chainnews.causality.internal.application.analysis.ProcessModelReview;
import org.springframework.boot.actuate.endpoint.annotation.Endpoint;
import org.springframework.boot.actuate.endpoint.annotation.WriteOperation;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.UUID;

/**
 * Operator-only redrive of Terra/Sol reviews whose paid call has an unknown outcome
 * ({@code POST /actuator/modelreviewredrive}, optional {@code requestId}, {@code limit}). Each scheduled request is
 * copied by the review worker into a new generation with a new fingerprint and paid for once more. Not exposed
 * over the web unless added to {@code management.endpoints.web.exposure.include}.
 */
@Component
@Endpoint(id = "modelreviewredrive")
class ModelReviewRedriveEndpoint {
    private static final int DEFAULT_LIMIT = 100;

    private final ProcessModelReview reviews;

    ModelReviewRedriveEndpoint(ProcessModelReview reviews) {
        this.reviews = reviews;
    }

    @WriteOperation
    Map<String, Object> redrive(@Nullable UUID requestId, @Nullable Integer limit) {
        var scheduled = reviews.scheduleUnknownOutcomeRedrive(requestId, limit == null ? DEFAULT_LIMIT : limit);
        return Map.of("errorCode", ProcessModelReview.OUTCOME_UNKNOWN_CODE, "scheduled", scheduled);
    }
}
