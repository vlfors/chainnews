package dev.vlfors.chainnews.causality.internal.adapter.persistence;

import dev.vlfors.chainnews.causality.internal.application.analysis.ModelReviewRequest;
import dev.vlfors.chainnews.causality.internal.application.port.CausalProviderRouteAttemptStore;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;

@Repository
class JdbcCausalProviderRouteAttemptStore implements CausalProviderRouteAttemptStore {
    private final JdbcClient jdbc;

    JdbcCausalProviderRouteAttemptStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public UUID started(
            ModelReviewRequest request,
            String promptVersion,
            String provider,
            String providerModel,
            int routeOrdinal,
            Instant at) {
        var attemptId = UUID.randomUUID();
        insert(
                attemptId,
                1,
                request,
                promptVersion,
                provider,
                providerModel,
                routeOrdinal,
                "STARTED",
                null,
                null,
                null,
                null,
                null,
                null,
                at);
        return attemptId;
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
            Instant at) {
        insert(
                attemptId,
                2,
                request,
                promptVersion,
                provider,
                providerModel,
                routeOrdinal,
                "COMPLETED",
                null,
                inputTokens,
                outputTokens,
                cachedInputTokens,
                estimatedCostUsd,
                latency,
                at);
    }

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
            Instant at) {
        if (!"FAILED".equals(status) && !"OUTCOME_UNKNOWN".equals(status)) {
            throw new IllegalArgumentException("unsupported provider route status: " + status);
        }
        insert(
                attemptId,
                2,
                request,
                promptVersion,
                provider,
                providerModel,
                routeOrdinal,
                status,
                errorCode,
                null,
                null,
                null,
                null,
                latency,
                at);
    }

    private void insert(
            UUID attemptId,
            int eventVersion,
            ModelReviewRequest request,
            String promptVersion,
            String provider,
            String providerModel,
            int routeOrdinal,
            String status,
            String errorCode,
            Integer inputTokens,
            Integer outputTokens,
            Long cachedInputTokens,
            Double estimatedCostUsd,
            Duration latency,
            Instant at) {
        jdbc.sql("""
                INSERT INTO causal_provider_route_attempt_events (
                    attempt_id, event_version, request_id, prompt_version, provider, provider_model,
                    route_ordinal, status, error_code, input_tokens, output_tokens, cached_input_tokens,
                    estimated_cost_usd, latency_ms, recorded_at
                ) VALUES (:attemptId, :eventVersion, :requestId, :promptVersion, :provider, :providerModel,
                    :routeOrdinal, :status, :errorCode, :inputTokens, :outputTokens, :cachedInputTokens,
                    :estimatedCostUsd, :latencyMs, :recordedAt)
                """)
                .param("attemptId", attemptId)
                .param("eventVersion", eventVersion)
                .param("requestId", request.requestId())
                .param("promptVersion", promptVersion)
                .param("provider", provider)
                .param("providerModel", providerModel)
                .param("routeOrdinal", routeOrdinal)
                .param("status", status)
                .param("errorCode", errorCode)
                .param("inputTokens", inputTokens)
                .param("outputTokens", outputTokens)
                .param("cachedInputTokens", cachedInputTokens)
                .param("estimatedCostUsd", estimatedCostUsd)
                .param("latencyMs", latency == null ? null : latency.toMillis())
                .param("recordedAt", utc(at))
                .update();
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }
}
