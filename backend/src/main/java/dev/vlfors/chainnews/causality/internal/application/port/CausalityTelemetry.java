package dev.vlfors.chainnews.causality.internal.application.port;

/** Bounded-cardinality metrics; labels never contain Event or candidate IDs. */
public interface CausalityTelemetry {
    void lifecycleMessage(String outcome);

    void manifest(String outcome);

    void binding(String outcome);

    void contextOutcome(String outcome);

    void temporalOutcome(String relation);

    void gatedPair(String reason);

    void groupCacheHit();
    /** REL-62: why a pair was analysed (NEW_PAIR, RULES_CHANGED, PAIR_CHANGED, GROUP_CHANGED, REUSED). */
    default void analysisReason(String reason) {}
    /** REL-63: a pair's earlier analysis reused because its pair fingerprint did not change. */
    default void pairAnalysisReused() {}

    void batch(
            String route,
            String status,
            int targets,
            int pairs,
            int events,
            int evidence,
            long estimatedInputTokens,
            double dedupRatio);

    void providerCall(
            String route,
            String outcome,
            long latencyMillis,
            Integer inputTokens,
            Integer outputTokens,
            Long cachedInputTokens);

    void validationFailure(String code);

    void qualityOutcome(String outcome);

    void conclusion(String analysisVersion, String route, String conclusion);

    void staleBeforeCommit();

    default void modelReview(String tier, String outcome) {}

    default void modelEscalation(String fromTier, String toTier, String reason) {}

    default void modelHardBlock(String reason) {}

    default void modelReviewProviderCall(
            String tier,
            String outcome,
            long latencyMillis,
            Integer inputTokens,
            Integer outputTokens,
            Long cachedInputTokens,
            Double estimatedCostUsd) {}

    default void modelReviewDispatch(String outcome) {}

    default void modelReviewQueueTransition(String state, int count) {}
}
