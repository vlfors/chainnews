package dev.vlfors.chainnews.causality.internal.adapter.persistence;

import dev.vlfors.chainnews.causality.analysisresults.CausalHypothesisSnapshot;
import dev.vlfors.chainnews.causality.analysisresults.OpenAssessmentVerification;
import dev.vlfors.chainnews.causality.analysisresults.PropositionAwareDossier;
import dev.vlfors.chainnews.causality.internal.application.analysis.ProviderCall;
import dev.vlfors.chainnews.causality.internal.application.port.OpenHypothesisWorkStore;
import dev.vlfors.chainnews.causality.internal.application.port.OpenModelReviewWorkStore;
import dev.vlfors.chainnews.causality.internal.domain.CausalAssessment;
import dev.vlfors.chainnews.causality.internal.domain.FinalAdjudication;
import dev.vlfors.chainnews.causality.internal.domain.CausalModelReviewOutcome;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

@Repository
class JdbcOpenHypothesisWorkStore implements OpenHypothesisWorkStore {
    private final JdbcClient jdbc;
    private final ObjectMapper json;

    JdbcOpenHypothesisWorkStore(JdbcClient jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Override
    @Transactional
    public Optional<ClaimedWork> claim(Instant now, Duration lease) {
        var token = UUID.randomUUID();
        var at = OffsetDateTime.ofInstant(now, ZoneOffset.UTC);
        jdbc.sql("""
                UPDATE causal_open_hypothesis_work
                SET status='FAILED', claimed_until=NULL, claim_token=NULL,
                    last_error_code='PROVIDER_OUTCOME_UNKNOWN', completion_code=NULL
                WHERE status='CLAIMED' AND claimed_until < :now AND provider_dispatched_at IS NOT NULL
                """).param("now", at).update();
        return jdbc.sql("""
                WITH picked AS (
                    SELECT work.hypothesis_id, work.hypothesis_version, work.action
                    FROM causal_open_hypothesis_work work
                    WHERE ((work.status='READY' AND work.available_at <= :now)
                        OR (work.status='CLAIMED' AND work.claimed_until < :now))
                    ORDER BY work.available_at, work.registered_at,
                             work.hypothesis_id, work.hypothesis_version, work.action
                    FOR UPDATE SKIP LOCKED LIMIT 1
                ), claimed AS (
                    UPDATE causal_open_hypothesis_work work
                    SET status='CLAIMED', attempt_count=attempt_count + 1, claimed_until=:until,
                        claim_token=:token, last_error_code=NULL, provider_dispatched_at=NULL
                    FROM picked
                    WHERE work.hypothesis_id=picked.hypothesis_id
                      AND work.hypothesis_version=picked.hypothesis_version AND work.action=picked.action
                    RETURNING work.hypothesis_id, work.hypothesis_version, work.action,
                        work.paid_work_key, work.attempt_count, work.claim_token
                )
                SELECT claimed.*, version.snapshot::text AS snapshot
                FROM claimed JOIN causal_open_hypothesis_versions version
                  ON version.hypothesis_id=claimed.hypothesis_id
                 AND version.hypothesis_version=claimed.hypothesis_version
                """)
                .param("now", at)
                .param("until", OffsetDateTime.ofInstant(now.plus(lease), ZoneOffset.UTC))
                .param("token", token)
                .query((row, number) -> new ClaimedWork(
                        row.getObject("hypothesis_id", UUID.class),
                        row.getLong("hypothesis_version"),
                        Action.valueOf(row.getString("action")),
                        row.getString("paid_work_key").strip(),
                        row.getInt("attempt_count"),
                        row.getObject("claim_token", UUID.class),
                        json.readValue(row.getString("snapshot"), CausalHypothesisSnapshot.class)))
                .optional();
    }

    @Override
    public boolean executable(ClaimedWork work) {
        return jdbc.sql("""
                SELECT EXISTS (
                    SELECT 1 FROM causal_open_hypothesis_current current
                    JOIN causal_open_hypothesis_versions claimed_version
                      ON claimed_version.hypothesis_id=:id
                     AND claimed_version.hypothesis_version=:version
                    JOIN causal_open_candidate_intake intake ON intake.hypothesis_id=current.hypothesis_id
                    WHERE current.hypothesis_id=:id
                      AND current.hypothesis_version=:version
                      AND current.material_fingerprint=claimed_version.material_fingerprint
                      AND intake.status='ACTIVE')
                """)
                .param("id", work.hypothesisId())
                .param("version", work.hypothesisVersion())
                .query(Boolean.class)
                .single();
    }

    @Override
    public void markProviderDispatched(ClaimedWork work, Instant dispatchedAt) {
        var updated = jdbc.sql("""
                UPDATE causal_open_hypothesis_work SET provider_dispatched_at=:at
                WHERE hypothesis_id=:id AND hypothesis_version=:version AND action=:action
                  AND status='CLAIMED' AND claim_token=:token AND provider_dispatched_at IS NULL
                """)
                .param("at", OffsetDateTime.ofInstant(dispatchedAt, ZoneOffset.UTC))
                .param("id", work.hypothesisId())
                .param("version", work.hypothesisVersion())
                .param("action", work.action().name())
                .param("token", work.claimToken())
                .update();
        if (updated != 1) throw new IllegalStateException("open hypothesis provider dispatch lease is stale");
    }

    @Override
    @Transactional
    public void completeAnalysis(
            ClaimedWork work,
            UUID analysisId,
            String inputFingerprint,
            CausalAssessment assessment,
            ProviderCall providerCall,
            PropositionAwareDossier dossier,
            OpenAssessmentVerification verification,
            FinalAdjudication lunaVerdict,
            Instant completedAt) {
        if (requeueSupersededReusableWork(work, completedAt)) return;
        var inserted = jdbc.sql("""
                INSERT INTO causal_open_hypothesis_assessments(
                    analysis_id,hypothesis_id,hypothesis_version,paid_work_key,input_fingerprint,
                    assessment,provider_call,dossier_fingerprint,dossier,verification,completed_at)
                VALUES (:analysis,:id,:version,:paid,:input,CAST(:assessment AS JSONB),CAST(:call AS JSONB),
                    :dossierFingerprint,CAST(:dossier AS JSONB),CAST(:verification AS JSONB),:at)
                ON CONFLICT (paid_work_key) DO NOTHING
                """)
                .param("analysis", analysisId)
                .param("id", work.hypothesisId())
                .param("version", work.hypothesisVersion())
                .param("paid", work.paidWorkKey())
                .param("input", inputFingerprint)
                .param("assessment", json.writeValueAsString(assessment))
                .param("call", json.writeValueAsString(providerCall))
                .param("dossierFingerprint", dossier.materialFingerprint())
                .param("dossier", json.writeValueAsString(dossier))
                .param("verification", json.writeValueAsString(verification))
                .param("at", OffsetDateTime.ofInstant(completedAt, ZoneOffset.UTC))
                .update();
        var stored = inserted == 1
                ? new StoredAssessment(
                        analysisId, work.hypothesisId(), work.hypothesisVersion(), dossier.materialFingerprint())
                : jdbc.sql("""
                        SELECT analysis_id,hypothesis_id,hypothesis_version,dossier_fingerprint
                        FROM causal_open_hypothesis_assessments WHERE paid_work_key=:paid
                        """)
                        .param("paid", work.paidWorkKey())
                        .query((row, number) -> new StoredAssessment(
                                row.getObject("analysis_id", UUID.class), row.getObject("hypothesis_id", UUID.class),
                                row.getLong("hypothesis_version"), row.getString("dossier_fingerprint")))
                        .single();
        if (!dossier.materialFingerprint().equals(stored.dossierFingerprint())) {
            throw new IllegalStateException("paid work key resolved to a different dossier");
        }
        if (lunaVerdict != null) {
            var accepted = lunaVerdict.outcome() == CausalModelReviewOutcome.LLM_ACCEPT;
            JdbcOpenModelReviewWorkStore.recordDecision(
                    jdbc,
                    json,
                    stored.analysisId(),
                    stored.hypothesisId(),
                    stored.dossierFingerprint(),
                    "LUNA",
                    stored.analysisId(),
                    new OpenModelReviewWorkStore.OpenDecision(
                            lunaVerdict.outcome().name(),
                            accepted ? lunaVerdict.relationType().name() : null,
                            accepted,
                            accepted ? "PUBLISHABLE" : "PROPOSITION_NOT_SUPPORTED"),
                    lunaVerdict,
                    completedAt);
        } else {
            enqueueTerra(stored, OffsetDateTime.ofInstant(completedAt, ZoneOffset.UTC));
        }
        complete(work, "ANALYZED", completedAt);
    }

    private void enqueueTerra(StoredAssessment stored, OffsetDateTime at) {
        jdbc.sql("""
                INSERT INTO causal_open_model_review_work(review_id,analysis_id,hypothesis_id,hypothesis_version,
                    tier,status,available_at,registered_at)
                SELECT :review,:analysis,:id,:version,'TERRA','READY',:at,:at
                WHERE NOT EXISTS (SELECT 1 FROM causal_open_decisions WHERE analysis_id=:analysis)
                ON CONFLICT (analysis_id,tier) DO NOTHING
                """)
                .param("review", UUID.randomUUID())
                .param("analysis", stored.analysisId())
                .param("id", stored.hypothesisId())
                .param("version", stored.hypothesisVersion())
                .param("at", at)
                .update();
    }

    /** A technical endpoint rebind during the provider call must not persist a dossier for the stale snapshot. */
    private boolean requeueSupersededReusableWork(ClaimedWork work, Instant at) {
        return jdbc.sql("""
                WITH latest AS (
                    SELECT current.hypothesis_version
                    FROM causal_open_hypothesis_current current
                    JOIN causal_open_hypothesis_versions claimed
                      ON claimed.hypothesis_id=current.hypothesis_id
                     AND claimed.hypothesis_version=:version
                    WHERE current.hypothesis_id=:id
                      AND current.hypothesis_version<>:version
                      AND current.material_fingerprint=claimed.material_fingerprint
                ), moved AS (
                    UPDATE causal_open_hypothesis_work work
                    SET hypothesis_version=latest.hypothesis_version, status='READY', available_at=:at,
                        registered_at=:at, claimed_until=NULL, claim_token=NULL,
                        provider_dispatched_at=NULL, last_error_code=NULL, completion_code=NULL,
                        completed_at=NULL
                    FROM latest
                    WHERE work.hypothesis_id=:id AND work.hypothesis_version=:version
                      AND work.action=:action AND work.status='CLAIMED' AND work.claim_token=:token
                    RETURNING 1
                )
                SELECT EXISTS (SELECT 1 FROM moved)
                """)
                .param("id", work.hypothesisId())
                .param("version", work.hypothesisVersion())
                .param("action", work.action().name())
                .param("token", work.claimToken())
                .param("at", OffsetDateTime.ofInstant(at, ZoneOffset.UTC))
                .query(Boolean.class)
                .single();
    }

    private record StoredAssessment(
            UUID analysisId, UUID hypothesisId, long hypothesisVersion, String dossierFingerprint) {}

    @Override
    public void completeWithoutAnalysis(ClaimedWork work, String completionCode, Instant completedAt) {
        complete(work, completionCode, completedAt);
    }

    @Override
    public int blockReady(String reason, Instant now) {
        return jdbc.sql("""
                UPDATE causal_open_hypothesis_work
                SET status='BUDGET_BLOCKED',available_at=:at,last_error_code=:reason,
                    claimed_until=NULL,claim_token=NULL,provider_dispatched_at=NULL,completion_code=NULL
                WHERE status='READY'
                """)
                .param("at", OffsetDateTime.ofInstant(now, ZoneOffset.UTC))
                .param("reason", reason)
                .update();
    }

    @Override
    public int resumeBudgetBlocked(Instant now) {
        return jdbc.sql("""
                UPDATE causal_open_hypothesis_work
                SET status='READY',available_at=:at,last_error_code=NULL
                WHERE status='BUDGET_BLOCKED' AND available_at <= :at
                """)
                .param("at", OffsetDateTime.ofInstant(now, ZoneOffset.UTC))
                .update();
    }

    private void complete(ClaimedWork work, String completionCode, Instant completedAt) {
        var updated = jdbc.sql("""
                UPDATE causal_open_hypothesis_work
                SET status='COMPLETED', completion_code=:code, completed_at=:at,
                    claimed_until=NULL, claim_token=NULL, last_error_code=NULL
                WHERE hypothesis_id=:id AND hypothesis_version=:version AND action=:action
                  AND status='CLAIMED' AND claim_token=:token
                """)
                .param("code", completionCode)
                .param("at", OffsetDateTime.ofInstant(completedAt, ZoneOffset.UTC))
                .param("id", work.hypothesisId())
                .param("version", work.hypothesisVersion())
                .param("action", work.action().name())
                .param("token", work.claimToken())
                .update();
        if (updated != 1) throw new IllegalStateException("open hypothesis work lease is stale");
    }

    @Override
    public void defer(ClaimedWork work, String reason, Instant now, Duration retryDelay) {
        jdbc.sql("""
                UPDATE causal_open_hypothesis_work
                SET status='BUDGET_BLOCKED', attempt_count=greatest(0,attempt_count - 1), available_at=:available,
                    claimed_until=NULL, claim_token=NULL, provider_dispatched_at=NULL,
                    last_error_code=:reason, completion_code=NULL
                WHERE hypothesis_id=:id AND hypothesis_version=:version AND action=:action
                  AND status='CLAIMED' AND claim_token=:token
                """)
                .param("available", OffsetDateTime.ofInstant(now.plus(retryDelay), ZoneOffset.UTC))
                .param("reason", reason)
                .param("id", work.hypothesisId())
                .param("version", work.hypothesisVersion())
                .param("action", work.action().name())
                .param("token", work.claimToken())
                .update();
    }

    @Override
    public void fail(ClaimedWork work, String errorCode, Instant now, Duration retryDelay, int maxAttempts) {
        jdbc.sql("""
                UPDATE causal_open_hypothesis_work
                SET status=CASE WHEN attempt_count >= :maxAttempts THEN 'FAILED' ELSE 'READY' END,
                    available_at=:available, claimed_until=NULL, claim_token=NULL,
                    provider_dispatched_at=NULL, last_error_code=:error, completion_code=NULL
                WHERE hypothesis_id=:id AND hypothesis_version=:version AND action=:action
                  AND status='CLAIMED' AND claim_token=:token
                """)
                .param("maxAttempts", maxAttempts)
                .param("available", OffsetDateTime.ofInstant(now.plus(retryDelay), ZoneOffset.UTC))
                .param("error", errorCode)
                .param("id", work.hypothesisId())
                .param("version", work.hypothesisVersion())
                .param("action", work.action().name())
                .param("token", work.claimToken())
                .update();
    }
}
