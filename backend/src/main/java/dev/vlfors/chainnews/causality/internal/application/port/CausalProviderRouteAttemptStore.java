package dev.vlfors.chainnews.causality.internal.application.port;

import dev.vlfors.chainnews.causality.internal.application.analysis.ModelReviewRequest;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

/** Append-only audit of each physical provider route used by a logical Terra call. */
public interface CausalProviderRouteAttemptStore {
    UUID started(
            ModelReviewRequest request,
            String promptVersion,
            String provider,
            String providerModel,
            int routeOrdinal,
            Instant at);

    void completed(
            UUID attemptId,
            ModelReviewRequest request,
            String promptVersion,
            String provider,
            String providerModel,
            int routeOrdinal,
            Integer inputTokens,
            Integer outputTokens,
            Long cachedInputTokens,
            Double estimatedCostUsd,
            Duration latency,
            Instant at);

    void failed(
            UUID attemptId,
            ModelReviewRequest request,
            String promptVersion,
            String provider,
            String providerModel,
            int routeOrdinal,
            String status,
            String errorCode,
            Duration latency,
            Instant at);

    static CausalProviderRouteAttemptStore noop() {
        return Noop.INSTANCE;
    }

    enum Noop implements CausalProviderRouteAttemptStore {
        INSTANCE;

        @Override
        public UUID started(
                ModelReviewRequest request,
                String promptVersion,
                String provider,
                String providerModel,
                int routeOrdinal,
                Instant at) {
            return UUID.randomUUID();
        }

        @Override
        public void completed(
                UUID attemptId,
                ModelReviewRequest request,
                String promptVersion,
                String provider,
                String providerModel,
                int routeOrdinal,
                Integer inputTokens,
                Integer outputTokens,
                Long cachedInputTokens,
                Double estimatedCostUsd,
                Duration latency,
                Instant at) {}

        @Override
        public void failed(
                UUID attemptId,
                ModelReviewRequest request,
                String promptVersion,
                String provider,
                String providerModel,
                int routeOrdinal,
                String status,
                String errorCode,
                Duration latency,
                Instant at) {}
    }
}
