package dev.vlfors.chainnews.causality.internal.adapter.persistence;

import dev.vlfors.chainnews.causality.internal.application.port.CausalPathWorkStore;
import dev.vlfors.chainnews.causality.internal.application.port.MechanismLegReviewer;
import dev.vlfors.chainnews.causality.runtimemanifest.EffectiveRuntimeManifestReader;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.UUID;

/**
 * Reuses the existing independently audited final review for a leg. A retrieval-only synthetic candidate
 * deliberately remains pending until it enters the ordinary hypothesis/review lifecycle.
 */
@Repository
class JdbcStoredMechanismLegReviewer implements MechanismLegReviewer {
    private final JdbcClient jdbc;
    private final ObjectMapper json;
    private final EffectiveRuntimeManifestReader runtimeManifests;

    JdbcStoredMechanismLegReviewer(
            JdbcClient jdbc, ObjectMapper json, EffectiveRuntimeManifestReader runtimeManifests) {
        this.jdbc = jdbc;
        this.json = json;
        this.runtimeManifests = runtimeManifests;
    }

    @Override
    public Result review(CausalPathWorkStore.Leg leg) {
        return jdbc.sql("""
                SELECT review.review_id,review.outcome,review.evidence_level,review.direction,review.result::text AS result
                FROM causal_hypothesis_bindings binding
                JOIN causal_model_reviews review ON review.hypothesis_id=binding.hypothesis_id
                JOIN causal_model_review_applications application ON application.review_id=review.review_id
                WHERE binding.candidate_id=:candidate AND binding.source_event_id=:source
                  AND binding.target_event_id=:target AND review.contract_version=2
                  AND review.model_tier IN ('TERRA','SOL')
                  AND review.review_key IS NOT NULL AND application.outcome='APPLIED'
                  AND application.runtime_manifest_fingerprint=:runtime
                  AND binding.lifecycle_version=(
                    SELECT max(current_binding.lifecycle_version) FROM causal_hypothesis_bindings current_binding
                    WHERE current_binding.candidate_id=binding.candidate_id
                      AND current_binding.source_event_id=binding.source_event_id
                      AND current_binding.target_event_id=binding.target_event_id)
                ORDER BY CASE review.model_tier WHEN 'SOL' THEN 0 ELSE 1 END,review.reviewed_at DESC
                LIMIT 1
                """)
                .param("candidate", leg.candidateId())
                .param("source", leg.causeEventId())
                .param("runtime", runtimeManifests.current().fingerprint())
                .param("target", leg.effectEventId())
                .query((row, number) -> {
                    var reviewId = row.getObject("review_id", UUID.class);
                    var outcome = row.getString("outcome");
                    var level = row.getString("evidence_level");
                    var direction = row.getString("direction");
                    var evidence = evidenceIds(json.readTree(row.getString("result")), leg, reviewId);
                    var verdict = "LLM_ACCEPT".equals(outcome)
                                    && "FORWARD".equals(direction)
                                    && ("SUPPORTED".equals(level) || "REPORTED".equals(level))
                            ? CausalPathWorkStore.LegVerdict.Outcome.ACCEPTED
                            : "LLM_REJECT".equals(outcome)
                                            || "REVERSE".equals(direction)
                                            || "COMMON_CAUSE".equals(direction)
                                    ? CausalPathWorkStore.LegVerdict.Outcome.REJECTED
                                    : CausalPathWorkStore.LegVerdict.Outcome.UNRESOLVED;
                    return (Result) new Result.Completed(new CausalPathWorkStore.LegVerdict(
                            reviewId, verdict, level == null ? "HYPOTHESIZED" : level, evidence));
                })
                .optional()
                .orElseGet(() -> new Result.Pending("AWAITING_INDEPENDENT_LEG_REVIEW"));
    }

    private static List<String> evidenceIds(JsonNode result, CausalPathWorkStore.Leg leg, UUID reviewId) {
        var ids = new ArrayList<String>();
        var values = result.path("finalAdjudication").path("evidenceIds");
        if (values.isArray())
            values.forEach(value -> {
                if (value.isTextual() && !value.asString().isBlank()) ids.add(value.asString());
            });
        if (ids.isEmpty()) ids.add("candidate:" + leg.candidateId());
        ids.add("review:" + reviewId);
        return List.copyOf(new LinkedHashSet<>(ids));
    }
}
