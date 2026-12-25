package dev.vlfors.chainnews.validation.internal.adapter.persistence;

import dev.vlfors.chainnews.causality.runtimemanifest.EffectiveRuntimeManifestReader;
import dev.vlfors.chainnews.validation.internal.application.port.ModelReviewApplicationAudit;
import dev.vlfors.chainnews.validation.internal.domain.SchedulingState;
import dev.vlfors.chainnews.validation.internal.domain.SemanticState;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;

/** PostgreSQL audit for terminal delivery outcomes that must not mutate immutable model reviews. */
@Repository
class JdbcModelReviewApplicationAudit implements ModelReviewApplicationAudit {
    private final JdbcClient jdbc;
    private final EffectiveRuntimeManifestReader manifests;
    private final ObjectMapper json;

    JdbcModelReviewApplicationAudit(JdbcClient jdbc, EffectiveRuntimeManifestReader manifests, ObjectMapper json) {
        this.jdbc = jdbc;
        this.manifests = manifests;
        this.json = json;
    }

    @Override
    public void record(UUID reviewId, UUID hypothesisId, UUID priorDecisionId, Outcome outcome, Instant recordedAt) {
        var manifest = manifests.current();
        jdbc.sql("""
                INSERT INTO causal_model_review_applications (
                    review_id, hypothesis_id, prior_decision_id, outcome, runtime_manifest,
                    runtime_manifest_fingerprint, recorded_at
                ) VALUES (:reviewId, :hypothesisId, :priorDecisionId, :outcome, CAST(:manifest AS JSONB),
                    :fingerprint, :recordedAt)
                ON CONFLICT (review_id) DO NOTHING
                """)
                .param("reviewId", reviewId)
                .param("hypothesisId", hypothesisId)
                .param("priorDecisionId", priorDecisionId)
                .param("outcome", outcome.name())
                .param("manifest", write(manifest.document()))
                .param("fingerprint", manifest.fingerprint())
                .param("recordedAt", recordedAt.atOffset(ZoneOffset.UTC))
                .update();
    }

    @Override
    public void recordOperational(
            UUID reviewId,
            UUID hypothesisId,
            UUID priorDecisionId,
            SemanticState semanticState,
            SchedulingState schedulingState,
            String reasonCode,
            Instant recordedAt) {
        var manifest = manifests.current();
        jdbc.sql("""
                INSERT INTO causal_model_review_applications (
                    review_id, hypothesis_id, prior_decision_id, outcome, semantic_state,
                    scheduling_state, reason_code, runtime_manifest, runtime_manifest_fingerprint, recorded_at
                ) VALUES (:reviewId, :hypothesisId, :priorDecisionId, 'OPERATIONAL', :semantic,
                    :scheduling, :reason, CAST(:manifest AS JSONB), :fingerprint, :recordedAt)
                ON CONFLICT (review_id) DO NOTHING
                """)
                .param("reviewId", reviewId)
                .param("hypothesisId", hypothesisId)
                .param("priorDecisionId", priorDecisionId)
                .param("semantic", semanticState.name())
                .param("scheduling", schedulingState.name())
                .param("reason", reasonCode)
                .param("manifest", write(manifest.document()))
                .param("fingerprint", manifest.fingerprint())
                .param("recordedAt", recordedAt.atOffset(ZoneOffset.UTC))
                .update();
    }

    private String write(Object value) {
        return json.writeValueAsString(value);
    }
}
