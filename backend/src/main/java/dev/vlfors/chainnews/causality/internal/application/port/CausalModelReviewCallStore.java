package dev.vlfors.chainnews.causality.internal.application.port;

import dev.vlfors.chainnews.causality.internal.application.analysis.ModelReviewRequest;

import dev.vlfors.chainnews.causality.internal.domain.CausalModelTier;

import java.time.Instant;
import java.util.List;

/** Durable fence around one paid Terra/Sol provider call for a semantic review input. */
public interface CausalModelReviewCallStore {
    enum State {
        STARTED,
        COMPLETED,
        OUTCOME_UNKNOWN
    }

    record Call(
            State state,
            String response,
            Integer inputTokens,
            Integer outputTokens,
            Long cachedInputTokens,
            long latencyMillis) {}

    Call begin(ModelReviewRequest request, String promptVersion, String model, Instant startedAt);

    /**
     * A second audit row for the same request, for example one structural repair.
     * {@code call_id} is new; the semantic key includes {@code promptVersion}.
     */
    default Call beginAdditional(ModelReviewRequest request, String promptVersion, String model, Instant startedAt) {
        throw new UnsupportedOperationException("additional review call is not available");
    }

    void complete(
            ModelReviewRequest request,
            String promptVersion,
            String response,
            Integer inputTokens,
            Integer outputTokens,
            Long cachedInputTokens,
            long latencyMillis,
            Instant completedAt);

    void failed(ModelReviewRequest request, String promptVersion, String errorCode, Instant failedAt);

    /**
     * Stores the evidence-contract diagnosis on the semantic repair row.
     * The JSON is invalid ids, catalog fingerprint and allow-list size only.
     */
    default void recordSemanticAudit(
            ModelReviewRequest request, String promptVersion, String auditJson, Instant recordedAt) {}

    /** Provider tokens of one tier, summed over completed calls. */
    record TierTokens(CausalModelTier tier, long inputTokens, long outputTokens) {}

    /** Tokens of completed Terra/Sol calls whose provider response arrived at or after {@code since}. */
    List<TierTokens> tokensSince(Instant since);
}
