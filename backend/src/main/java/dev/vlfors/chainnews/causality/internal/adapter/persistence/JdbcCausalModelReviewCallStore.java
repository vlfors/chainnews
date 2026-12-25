package dev.vlfors.chainnews.causality.internal.adapter.persistence;

import dev.vlfors.chainnews.causality.internal.application.analysis.ModelReviewRequest;
import dev.vlfors.chainnews.causality.internal.application.port.CausalModelReviewCallStore;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import dev.vlfors.chainnews.causality.internal.domain.CausalModelTier;

/** PostgreSQL call fence: a crashed in-flight call is never silently paid for twice. */
@Repository
class JdbcCausalModelReviewCallStore implements CausalModelReviewCallStore {
    private final JdbcClient jdbc;

    JdbcCausalModelReviewCallStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Call begin(ModelReviewRequest request, String promptVersion, String model, Instant startedAt) {
        var inserted = jdbc.sql("""
                INSERT INTO causal_model_review_calls (
                    call_id, request_id, hypothesis_id, input_fingerprint, model_tier, prompt_version, model,
                    status, attempt_count, started_at, updated_at
                ) VALUES (:id, :id, :hypothesis, :fingerprint, :tier, :prompt, :model,
                    'STARTED', 1, :now, :now)
                ON CONFLICT (hypothesis_id, input_fingerprint, model_tier, prompt_version) DO NOTHING
                """)
                        .param("id", request.requestId())
                        .param("hypothesis", request.hypothesisId())
                        .param("fingerprint", request.inputFingerprint())
                        .param("tier", request.nextTier().name())
                        .param("prompt", promptVersion)
                        .param("model", model)
                        .param("now", utc(startedAt))
                        .update()
                == 1;
        if (inserted) return new Call(State.STARTED, null, null, null, null, 0);

        return reopen(request, promptVersion, startedAt);
    }

    @Override
    public Call beginAdditional(ModelReviewRequest request, String promptVersion, String model, Instant startedAt) {
        var inserted = jdbc.sql("""
                INSERT INTO causal_model_review_calls (
                    call_id, request_id, hypothesis_id, input_fingerprint, model_tier, prompt_version, model,
                    status, attempt_count, started_at, updated_at
                ) VALUES (:callId, :requestId, :hypothesis, :fingerprint, :tier, :prompt, :model,
                    'STARTED', 1, :now, :now)
                ON CONFLICT (hypothesis_id, input_fingerprint, model_tier, prompt_version) DO NOTHING
                """)
                        .param("callId", UUID.randomUUID())
                        .param("requestId", request.requestId())
                        .param("hypothesis", request.hypothesisId())
                        .param("fingerprint", request.inputFingerprint())
                        .param("tier", request.nextTier().name())
                        .param("prompt", promptVersion)
                        .param("model", model)
                        .param("now", utc(startedAt))
                        .update()
                == 1;
        if (inserted) return new Call(State.STARTED, null, null, null, null, 0);
        return read(request, promptVersion);
    }

    private Call reopen(ModelReviewRequest request, String promptVersion, Instant startedAt) {

        var existing = read(request, promptVersion);
        if (existing.state() != State.OUTCOME_UNKNOWN) return existing;
        var restarted = jdbc.sql("""
                UPDATE causal_model_review_calls SET status='STARTED', attempt_count=attempt_count+1,
                    error_code=NULL, started_at=:now, completed_at=NULL, updated_at=:now
                WHERE hypothesis_id=:hypothesis AND input_fingerprint=:fingerprint AND model_tier=:tier
                  AND prompt_version=:prompt AND status='FAILED'
                """)
                        .param("hypothesis", request.hypothesisId())
                        .param("fingerprint", request.inputFingerprint())
                        .param("tier", request.nextTier().name())
                        .param("prompt", promptVersion)
                        .param("now", utc(startedAt))
                        .update()
                == 1;
        return restarted ? new Call(State.STARTED, null, null, null, null, 0) : existing;
    }

    @Override
    public void complete(
            ModelReviewRequest request,
            String promptVersion,
            String response,
            Integer inputTokens,
            Integer outputTokens,
            Long cachedInputTokens,
            long latencyMillis,
            Instant completedAt) {
        var updated = jdbc.sql("""
                UPDATE causal_model_review_calls SET status='COMPLETED', response_text=:response,
                    input_tokens=:input, output_tokens=:output, cached_input_tokens=:cached, latency_ms=:latency,
                    completed_at=:now, updated_at=:now
                WHERE hypothesis_id=:hypothesis AND input_fingerprint=:fingerprint AND model_tier=:tier
                  AND prompt_version=:prompt AND status='STARTED'
                """)
                .param("response", response)
                .param("input", inputTokens)
                .param("output", outputTokens)
                .param("cached", cachedInputTokens)
                .param("latency", latencyMillis)
                .param("hypothesis", request.hypothesisId())
                .param("fingerprint", request.inputFingerprint())
                .param("tier", request.nextTier().name())
                .param("prompt", promptVersion)
                .param("now", utc(completedAt))
                .update();
        if (updated != 1) throw new IllegalStateException("model review call lost its durable STARTED fence");
    }

    @Override
    public void recordSemanticAudit(
            ModelReviewRequest request, String promptVersion, String auditJson, Instant recordedAt) {
        var updated = jdbc.sql("""
                UPDATE causal_model_review_calls SET semantic_audit = CAST(:audit AS JSONB), updated_at = :now
                WHERE hypothesis_id=:hypothesis AND input_fingerprint=:fingerprint AND model_tier=:tier
                  AND prompt_version=:prompt AND status='STARTED'
                """)
                .param("audit", auditJson)
                .param("hypothesis", request.hypothesisId())
                .param("fingerprint", request.inputFingerprint())
                .param("tier", request.nextTier().name())
                .param("prompt", promptVersion)
                .param("now", utc(recordedAt))
                .update();
        if (updated != 1) throw new IllegalStateException("semantic repair audit lost its durable STARTED fence");
    }

    @Override
    public void failed(ModelReviewRequest request, String promptVersion, String errorCode, Instant failedAt) {
        jdbc.sql("""
                UPDATE causal_model_review_calls SET status='FAILED', error_code=:error,
                    completed_at=:now, updated_at=:now
                WHERE hypothesis_id=:hypothesis AND input_fingerprint=:fingerprint AND model_tier=:tier
                  AND prompt_version=:prompt AND status='STARTED'
                """)
                .param("error", errorCode)
                .param("hypothesis", request.hypothesisId())
                .param("fingerprint", request.inputFingerprint())
                .param("tier", request.nextTier().name())
                .param("prompt", promptVersion)
                .param("now", utc(failedAt))
                .update();
    }

    private Call read(ModelReviewRequest request, String promptVersion) {
        return jdbc.sql("""
                SELECT status, response_text, input_tokens, output_tokens, cached_input_tokens, latency_ms
                FROM causal_model_review_calls
                WHERE hypothesis_id=:hypothesis AND input_fingerprint=:fingerprint AND model_tier=:tier
                  AND prompt_version=:prompt
                """)
                .param("hypothesis", request.hypothesisId())
                .param("fingerprint", request.inputFingerprint())
                .param("tier", request.nextTier().name())
                .param("prompt", promptVersion)
                .query((row, n) -> {
                    var status = row.getString("status");
                    if ("COMPLETED".equals(status))
                        return new Call(
                                State.COMPLETED,
                                row.getString("response_text"),
                                row.getObject("input_tokens", Integer.class),
                                row.getObject("output_tokens", Integer.class),
                                row.getObject("cached_input_tokens", Long.class),
                                row.getLong("latency_ms"));
                    return new Call(State.OUTCOME_UNKNOWN, null, null, null, null, 0);
                })
                .single();
    }

    @Override
    public List<TierTokens> tokensSince(Instant since) {
        return jdbc.sql("""
                SELECT model_tier, sum(input) AS input, sum(output) AS output FROM (
                    SELECT model_tier, coalesce(input_tokens, 0) AS input, coalesce(output_tokens, 0) AS output
                    FROM causal_model_review_calls
                    WHERE status = 'COMPLETED' AND completed_at >= :since
                    UNION ALL
                    SELECT tier AS model_tier, coalesce(input_tokens, 0) AS input, coalesce(output_tokens, 0) AS output
                    FROM causal_open_model_reviews
                    WHERE completed_at >= :since
                ) usage
                GROUP BY model_tier
                """)
                .param("since", utc(since))
                .query((row, n) -> new TierTokens(
                        CausalModelTier.valueOf(row.getString("model_tier")),
                        row.getLong("input"),
                        row.getLong("output")))
                .list();
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }
}
