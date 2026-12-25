package dev.vlfors.chainnews.validation.internal.application.port;

import dev.vlfors.chainnews.validation.internal.domain.SchedulingState;
import dev.vlfors.chainnews.validation.internal.domain.SemanticState;

import java.time.Instant;
import java.util.UUID;

/** Immutable application-side outcome of a model review; it makes stale deliveries observable. */
public interface ModelReviewApplicationAudit {
    enum Outcome {
        APPLIED,
        STALE,
        OPERATIONAL
    }

    void record(UUID reviewId, UUID hypothesisId, UUID priorDecisionId, Outcome outcome, Instant recordedAt);

    void recordOperational(
            UUID reviewId,
            UUID hypothesisId,
            UUID priorDecisionId,
            SemanticState semanticState,
            SchedulingState schedulingState,
            String reasonCode,
            Instant recordedAt);
}
