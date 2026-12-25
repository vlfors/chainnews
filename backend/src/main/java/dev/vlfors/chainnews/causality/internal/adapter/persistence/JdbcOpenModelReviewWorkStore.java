package dev.vlfors.chainnews.causality.internal.adapter.persistence;

import dev.vlfors.chainnews.causality.analysisresults.OpenAssessmentVerification;
import dev.vlfors.chainnews.causality.analysisresults.PropositionAwareDossier;
import dev.vlfors.chainnews.causality.internal.application.analysis.ModelReviewVerdict;
import dev.vlfors.chainnews.causality.internal.application.analysis.OpenPendingModelReview;
import dev.vlfors.chainnews.causality.internal.application.analysis.OpenModelAdjudication;
import dev.vlfors.chainnews.causality.internal.application.port.OpenModelReviewWorkStore;
import dev.vlfors.chainnews.causality.internal.domain.CausalAssessment;
import dev.vlfors.chainnews.causality.internal.domain.CausalModelTier;
import dev.vlfors.chainnews.causality.internal.domain.FinalAdjudication;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.sql.Types;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.Optional;
import java.util.UUID;

@Repository
class JdbcOpenModelReviewWorkStore implements OpenModelReviewWorkStore {
    private final JdbcClient jdbc;
    private final ObjectMapper json;

    JdbcOpenModelReviewWorkStore(JdbcClient jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Override
    public int markBudgetBlocked(String reason, Instant now) {
        return jdbc.sql("""
                UPDATE causal_open_model_review_work
                SET status='BUDGET_BLOCKED',available_at=:at,last_error_code=:reason,
                    last_error_stage=NULL,last_error_detail=NULL
                WHERE status='READY'
                """).param("at", utc(now)).param("reason", reason).update();
    }

    @Override
    public int resumeBudgetBlocked(Instant now) {
        return jdbc.sql("""
                UPDATE causal_open_model_review_work
                SET status='READY',available_at=:at,last_error_code=NULL,
                    last_error_stage=NULL,last_error_detail=NULL
                WHERE status='BUDGET_BLOCKED' AND available_at <= :at
                """).param("at", utc(now)).update();
    }

    @Override
    public void block(OpenPendingModelReview review, String reason, Instant now) {
        jdbc.sql("""
                UPDATE causal_open_model_review_work
                SET status='BUDGET_BLOCKED',available_at=:at,claimed_until=NULL,claim_token=NULL,
                    provider_dispatched_at=NULL,last_error_code=:reason,
                    last_error_stage=NULL,last_error_detail=NULL,
                    attempt_count=GREATEST(attempt_count-1,0)
                WHERE review_id=:id AND status='CLAIMED' AND claim_token=:token
                """)
                .param("at", utc(now))
                .param("reason", reason)
                .param("id", review.reviewId())
                .param("token", review.claimToken())
                .update();
    }

    @Override
    @Transactional
    public Optional<OpenPendingModelReview> claim(Instant now, Duration lease) {
        var at = utc(now);
        jdbc.sql("""
                UPDATE causal_open_model_review_work
                SET status='FAILED', claimed_until=NULL, claim_token=NULL,
                    last_error_code='PROVIDER_OUTCOME_UNKNOWN'
                WHERE status='CLAIMED' AND claimed_until < :now AND provider_dispatched_at IS NOT NULL
                """).param("now", at).update();
        var token = UUID.randomUUID();
        return jdbc.sql("""
                WITH picked AS (
                    SELECT review_id FROM causal_open_model_review_work
                    WHERE ((status='READY' AND available_at <= :now)
                        OR (status='CLAIMED' AND claimed_until < :now))
                    ORDER BY available_at, registered_at, review_id
                    FOR UPDATE SKIP LOCKED LIMIT 1
                ), claimed AS (
                    UPDATE causal_open_model_review_work work
                    SET status='CLAIMED', attempt_count=attempt_count+1, claimed_until=:until,
                        claim_token=:token, provider_dispatched_at=NULL, last_error_code=NULL,
                        last_error_stage=NULL,last_error_detail=NULL
                    FROM picked WHERE work.review_id=picked.review_id
                    RETURNING work.*
                )
                SELECT claimed.*, assessment.dossier::text AS dossier,
                       assessment.assessment::text AS luna_assessment,
                       assessment.verification::text AS verification,
                       previous.verdict::text AS previous_verdict,
                       EXISTS (SELECT 1 FROM causal_open_candidate_intake intake
                           WHERE intake.hypothesis_id=claimed.hypothesis_id AND intake.status='ACTIVE'
                             AND intake.processing_state='REGISTERED') AS input_current
                FROM claimed
                JOIN causal_open_hypothesis_assessments assessment ON assessment.analysis_id=claimed.analysis_id
                LEFT JOIN causal_open_model_reviews previous ON previous.review_id=claimed.previous_review_id
                """)
                .param("now", at)
                .param("until", utc(now.plus(lease)))
                .param("token", token)
                .query((row, number) -> new OpenPendingModelReview(
                        row.getObject("review_id", UUID.class),
                        row.getObject("analysis_id", UUID.class),
                        CausalModelTier.valueOf(row.getString("tier")),
                        row.getInt("attempt_count"),
                        row.getObject("claim_token", UUID.class),
                        json.readValue(row.getString("dossier"), PropositionAwareDossier.class),
                        json.readValue(row.getString("luna_assessment"), CausalAssessment.class),
                        json.readValue(row.getString("verification"), OpenAssessmentVerification.class),
                        row.getString("previous_verdict") == null
                                ? null
                                : json.readValue(row.getString("previous_verdict"), ModelReviewVerdict.class),
                        row.getBoolean("input_current")))
                .optional();
    }

    @Override
    public void markProviderDispatched(OpenPendingModelReview review, Instant at) {
        var updated = jdbc.sql("""
                UPDATE causal_open_model_review_work SET provider_dispatched_at=:at
                WHERE review_id=:id AND status='CLAIMED' AND claim_token=:token
                  AND provider_dispatched_at IS NULL
                """)
                .param("at", utc(at))
                .param("id", review.reviewId())
                .param("token", review.claimToken())
                .update();
        if (updated != 1) throw new IllegalStateException("open model review lease is stale");
    }

    @Override
    @Transactional
    public void complete(
            OpenPendingModelReview review,
            OpenModelAdjudication adjudication,
            boolean scheduleSol,
            OpenDecision decision,
            Instant at) {
        var verdict = adjudication.verdict();
        jdbc.sql("""
                INSERT INTO causal_open_model_reviews(review_id,analysis_id,tier,dossier_fingerprint,verdict,
                    input_tokens,output_tokens,cached_input_tokens,latency_ms,completed_at)
                VALUES (:review,:analysis,:tier,:dossier,CAST(:verdict AS JSONB),:input,:output,:cached,:latency,:at)
                ON CONFLICT (review_id) DO NOTHING
                """)
                .param("review", review.reviewId())
                .param("analysis", review.analysisId())
                .param("tier", review.tier().name())
                .param("dossier", review.dossier().materialFingerprint())
                .param("verdict", json.writeValueAsString(verdict))
                .param("input", adjudication.inputTokens(), Types.INTEGER)
                .param("output", adjudication.outputTokens(), Types.INTEGER)
                .param("cached", adjudication.cachedInputTokens(), Types.BIGINT)
                .param("latency", adjudication.latencyMillis())
                .param("at", utc(at))
                .update();
        var updated = jdbc.sql("""
                UPDATE causal_open_model_review_work SET status='COMPLETED',completed_at=:at,
                    claimed_until=NULL,claim_token=NULL,last_error_code=NULL
                WHERE review_id=:id AND status='CLAIMED' AND claim_token=:token
                """)
                .param("at", utc(at))
                .param("id", review.reviewId())
                .param("token", review.claimToken())
                .update();
        if (updated != 1) throw new IllegalStateException("open model review completion lease is stale");
        if (scheduleSol) {
            jdbc.sql("""
                    INSERT INTO causal_open_model_review_work(review_id,analysis_id,hypothesis_id,hypothesis_version,
                        tier,previous_review_id,status,available_at,registered_at)
                    VALUES (:review,:analysis,:hypothesis,:version,'SOL',:previous,'READY',:at,:at)
                    ON CONFLICT (analysis_id,tier) DO NOTHING
                    """)
                    .param("review", UUID.randomUUID())
                    .param("analysis", review.analysisId())
                    .param("hypothesis", review.dossier().hypothesis().hypothesisId())
                    .param("version", review.dossier().hypothesis().hypothesisVersion())
                    .param("previous", review.reviewId())
                    .param("at", utc(at))
                    .update();
        }
        if (decision != null) {
            recordDecision(
                    jdbc,
                    json,
                    review.analysisId(),
                    review.dossier().hypothesis().hypothesisId(),
                    review.dossier().materialFingerprint(),
                    review.tier().name(),
                    review.reviewId(),
                    decision,
                    null,
                    at);
        }
    }

    @Override
    public void fail(
            OpenPendingModelReview review, String errorCode, Instant now, Duration retryDelay, int maxAttempts) {
        fail(review, errorCode, "RUNTIME", errorCode, now, retryDelay, maxAttempts);
    }

    @Override
    public void fail(
            OpenPendingModelReview review,
            String errorCode,
            String errorStage,
            String safeDetail,
            Instant now,
            Duration retryDelay,
            int maxAttempts) {
        jdbc.sql("""
                UPDATE causal_open_model_review_work
                SET status=CASE WHEN attempt_count >= :max THEN 'FAILED' ELSE 'READY' END,
                    available_at=:available,claimed_until=NULL,claim_token=NULL,provider_dispatched_at=NULL,
                    last_error_code=:error,last_error_stage=:stage,last_error_detail=:detail
                WHERE review_id=:id AND status='CLAIMED' AND claim_token=:token
                """)
                .param("max", maxAttempts)
                .param("available", utc(now.plus(retryDelay)))
                .param("error", errorCode)
                .param("stage", errorStage)
                .param("detail", safeDetail)
                .param("id", review.reviewId())
                .param("token", review.claimToken())
                .update();
    }

    private static OffsetDateTime utc(Instant value) {
        return OffsetDateTime.ofInstant(value, ZoneOffset.UTC);
    }

    static void recordDecision(
            JdbcClient jdbc,
            ObjectMapper json,
            UUID analysisId,
            UUID hypothesisId,
            String dossierFingerprint,
            String tier,
            UUID causationId,
            OpenDecision decision,
            FinalAdjudication lunaVerdict,
            Instant at) {
        var inserted = jdbc.sql("""
                INSERT INTO causal_open_decisions(analysis_id,hypothesis_id,authoritative_tier,outcome,
                    relation_type,publishable,publication_reason,dossier_fingerprint,luna_verdict,decided_at)
                VALUES (:analysis,:hypothesis,:tier,:outcome,:relation,:publishable,:reason,:dossier,
                    CAST(:lunaVerdict AS JSONB),:at)
                ON CONFLICT (analysis_id) DO NOTHING
                """)
                .param("analysis", analysisId)
                .param("hypothesis", hypothesisId)
                .param("tier", tier)
                .param("outcome", decision.outcome())
                .param("relation", decision.relationType(), Types.VARCHAR)
                .param("publishable", decision.publishable())
                .param("reason", decision.publicationReason())
                .param("dossier", dossierFingerprint)
                .param("lunaVerdict", lunaVerdict == null ? null : json.writeValueAsString(lunaVerdict), Types.VARCHAR)
                .param("at", utc(at))
                .update();
        if (inserted == 0) return;
        var messageId = UUID.randomUUID();
        var payload = new LinkedHashMap<String, Object>();
        payload.put("messageId", messageId);
        payload.put("schemaVersion", 1);
        payload.put("analysisId", analysisId);
        payload.put("openHypothesisId", hypothesisId);
        payload.put("correlationId", hypothesisId);
        payload.put("causationId", causationId);
        payload.put("decidedAt", at);
        jdbc.sql("""
                INSERT INTO outbox_events(event_id,aggregate_type,aggregate_id,aggregate_version,event_type,topic,
                    partition_key,correlation_id,causation_id,schema_version,payload,status,attempt_count,
                    available_at,created_at)
                VALUES (:message,'OPEN_CAUSAL_DECISION',:analysis,1,'causal-open-decision.completed',
                    'causal-open-decision.completed.v1',:partition,:correlation,:causation,1,CAST(:payload AS JSONB),
                    'PENDING',0,:at,:at)
                ON CONFLICT (aggregate_type,aggregate_id,event_type,aggregate_version) DO NOTHING
                """)
                .param("message", messageId)
                .param("analysis", analysisId)
                .param("partition", hypothesisId.toString())
                .param("correlation", hypothesisId)
                .param("causation", causationId)
                .param("payload", json.writeValueAsString(payload))
                .param("at", utc(at))
                .update();
    }
}
