package dev.vlfors.chainnews;

import org.springframework.jdbc.core.simple.JdbcClient;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Reads terminal work that is intentionally absent from the runnable backlog. */
final class BenchmarkTechnicalCompletion {
    private BenchmarkTechnicalCompletion() {}

    static Map<String, Object> read(JdbcClient db) {
        var result = new LinkedHashMap<String, Object>();
        result.put("currentFailedGroups", count(db, """
                SELECT count(*) FROM causal_target_state state
                JOIN causal_target_groups grp ON grp.group_id = state.current_group_id
                WHERE grp.status = 'FAILED'
                """));
        result.put("currentFailedPairs", count(db, """
                SELECT count(*) FROM causal_target_state state
                JOIN causal_target_groups grp ON grp.group_id = state.current_group_id
                JOIN causal_group_pairs pair ON pair.group_id = grp.group_id
                WHERE pair.status = 'FAILED'
                """));
        result.put("currentFailureCodes", db.sql("""
                SELECT coalesce(pair.last_error_code, grp.last_error_code, 'UNKNOWN') || '=' || count(*)
                FROM causal_target_state state
                JOIN causal_target_groups grp ON grp.group_id = state.current_group_id
                JOIN causal_group_pairs pair ON pair.group_id = grp.group_id
                WHERE pair.status = 'FAILED'
                GROUP BY coalesce(pair.last_error_code, grp.last_error_code, 'UNKNOWN') ORDER BY 1
                """).query(String.class).list());
        result.put("affectedPairs", db.sql("""
                WITH latest_technical AS (
                    SELECT DISTINCT ON (review.hypothesis_id)
                           review.review_id,review.hypothesis_id,review.outcome,review.reviewed_at,
                           review.analysis_id,review.model_tier,review.hard_block_codes
                    FROM causal_model_reviews review
                    ORDER BY review.hypothesis_id,review.reviewed_at DESC,review.review_id DESC)
                SELECT DISTINCT source_id || '>' || target_id FROM (
                    SELECT candidate.source_event_id::text AS source_id,
                           candidate.target_event_id::text AS target_id
                    FROM causal_target_state state
                    JOIN causal_target_groups grp ON grp.group_id = state.current_group_id
                    JOIN causal_group_pairs pair ON pair.group_id = grp.group_id AND pair.status = 'FAILED'
                    JOIN causal_candidates candidate ON candidate.candidate_id = pair.candidate_id
                    UNION ALL
                    SELECT CASE WHEN source.endpoint_kind='EVENT' THEN source.event_id::text
                                ELSE 'mention:' || source.endpoint_id::text END,
                           CASE WHEN target.endpoint_kind='EVENT' THEN target.event_id::text
                                ELSE 'mention:' || target.endpoint_id::text END
                    FROM causal_open_hypothesis_work work
                    JOIN causal_open_hypothesis_versions version
                      ON version.hypothesis_id=work.hypothesis_id
                     AND version.hypothesis_version=work.hypothesis_version
                    JOIN causal_endpoint_snapshots source
                      ON source.snapshot_fingerprint=version.source_endpoint_snapshot_fingerprint
                    JOIN causal_endpoint_snapshots target
                      ON target.snapshot_fingerprint=version.target_endpoint_snapshot_fingerprint
                    WHERE work.status='FAILED'
                    UNION ALL
                    SELECT CASE WHEN source.endpoint_kind='EVENT' THEN source.event_id::text
                                ELSE 'mention:' || source.endpoint_id::text END,
                           CASE WHEN target.endpoint_kind='EVENT' THEN target.event_id::text
                                ELSE 'mention:' || target.endpoint_id::text END
                    FROM causal_open_model_review_work work
                    JOIN causal_open_hypothesis_versions version
                      ON version.hypothesis_id=work.hypothesis_id
                     AND version.hypothesis_version=work.hypothesis_version
                    JOIN causal_endpoint_snapshots source
                      ON source.snapshot_fingerprint=version.source_endpoint_snapshot_fingerprint
                    JOIN causal_endpoint_snapshots target
                      ON target.snapshot_fingerprint=version.target_endpoint_snapshot_fingerprint
                    WHERE work.status='FAILED'
                    UNION ALL
                    SELECT CASE WHEN intake.source_endpoint->>'kind'='EVENT'
                                THEN intake.source_endpoint->>'eventId'
                                ELSE 'mention:' || (intake.source_endpoint->>'endpointId') END,
                           CASE WHEN intake.target_endpoint->>'kind'='EVENT'
                                THEN intake.target_endpoint->>'eventId'
                                ELSE 'mention:' || (intake.target_endpoint->>'endpointId') END
                    FROM causal_open_candidate_intake intake
                    WHERE intake.processing_state='FAILED'
                    UNION ALL
                    SELECT analysis.source_event_id::text,analysis.target_event_id::text
                    FROM latest_technical latest
                    JOIN relation_hypotheses hypothesis ON hypothesis.hypothesis_id=latest.hypothesis_id
                    JOIN causal_analysis_results analysis ON analysis.analysis_id=latest.analysis_id
                    JOIN causal_target_groups grp ON grp.group_id=analysis.group_id
                    LEFT JOIN causal_target_state state ON state.target_event_id=grp.target_event_id
                    LEFT JOIN causal_decisions decision ON decision.decision_id=hypothesis.latest_decision_id
                    WHERE latest.outcome='TECHNICAL_BLOCKED'
                      AND (decision.decided_at IS NULL OR decision.decided_at<=latest.reviewed_at)
                      AND (state.current_generation IS NULL OR state.current_generation<=grp.target_generation)
                ) failures
                WHERE source_id IS NOT NULL AND target_id IS NOT NULL
                ORDER BY 1 LIMIT 250
                """).query(String.class).list());
        result.put("affectedTechnicalFailures", affectedTechnicalFailures(db));
        result.put("schemaRepairExhausted", count(db, """
                SELECT count(*) FROM causal_model_reviews
                WHERE outcome = 'TECHNICAL_BLOCKED'
                  AND hard_block_codes @> '["SCHEMA_REPAIR_EXHAUSTED"]'::jsonb
                """));
        result.put("latestUnresolvedTechnicalReviews", count(db, """
                WITH latest AS (
                    SELECT DISTINCT ON (review.hypothesis_id) review.hypothesis_id, review.outcome,
                           review.reviewed_at, review.analysis_id
                    FROM causal_model_reviews review
                    ORDER BY review.hypothesis_id, review.reviewed_at DESC, review.review_id DESC)
                SELECT count(*) FROM latest
                JOIN relation_hypotheses hypothesis ON hypothesis.hypothesis_id = latest.hypothesis_id
                JOIN causal_analysis_results analysis ON analysis.analysis_id = latest.analysis_id
                JOIN causal_target_groups grp ON grp.group_id = analysis.group_id
                LEFT JOIN causal_target_state state ON state.target_event_id = grp.target_event_id
                LEFT JOIN causal_decisions decision ON decision.decision_id = hypothesis.latest_decision_id
                WHERE latest.outcome = 'TECHNICAL_BLOCKED'
                  AND (decision.decided_at IS NULL OR decision.decided_at <= latest.reviewed_at)
                  AND (state.current_generation IS NULL OR state.current_generation <= grp.target_generation)
                """));
        result.put("openHydrationFailed", count(db, """
                SELECT count(*) FROM causal_open_candidate_intake WHERE processing_state='FAILED'
                """));
        result.put("openHypothesisWorkFailed", count(db, """
                SELECT count(*) FROM causal_open_hypothesis_work WHERE status='FAILED'
                """));
        result.put("openModelReviewWorkFailed", count(db, """
                SELECT count(*) FROM causal_open_model_review_work WHERE status='FAILED'
                """));
        result.put("providerOutcomeUnknown", count(db, """
                SELECT count(*) FROM causal_open_hypothesis_work
                WHERE last_error_code='PROVIDER_OUTCOME_UNKNOWN'
                """));
        result.put("outboxFailed", count(db, """
                SELECT count(*) FROM outbox_events WHERE status='FAILED'
                """));
        result.put("unappliedTerminalReviews", count(db, """
                SELECT count(*) FROM causal_model_reviews review
                WHERE NOT EXISTS (
                    SELECT 1 FROM causal_model_review_applications application
                    WHERE application.review_id=review.review_id)
                  AND NOT EXISTS (
                    SELECT 1 FROM causal_model_review_requests forwarded
                    WHERE forwarded.previous_review_id=review.review_id AND forwarded.next_tier='SOL')
                  AND EXISTS (
                    SELECT 1 FROM outbox_events event
                    WHERE event.aggregate_type='CAUSAL_MODEL_REVIEW'
                      AND event.aggregate_id=review.review_id
                      AND event.event_type='causal-model-review.completed'
                      AND event.status='PUBLISHED')
                """));
        result.put("unresolvedTechnicalCodes", db.sql("""
                WITH latest AS (
                    SELECT DISTINCT ON (review.hypothesis_id) review.hypothesis_id, review.outcome,
                           review.reviewed_at, review.hard_block_codes, review.analysis_id
                    FROM causal_model_reviews review
                    ORDER BY review.hypothesis_id, review.reviewed_at DESC, review.review_id DESC)
                SELECT coalesce((
                        SELECT string_agg(code, ',' ORDER BY code)
                        FROM jsonb_array_elements_text(latest.hard_block_codes) AS code
                    ), '-') || '=' || count(*)
                FROM latest
                JOIN relation_hypotheses hypothesis ON hypothesis.hypothesis_id = latest.hypothesis_id
                JOIN causal_analysis_results analysis ON analysis.analysis_id = latest.analysis_id
                JOIN causal_target_groups grp ON grp.group_id = analysis.group_id
                LEFT JOIN causal_target_state state ON state.target_event_id = grp.target_event_id
                LEFT JOIN causal_decisions decision ON decision.decision_id = hypothesis.latest_decision_id
                WHERE latest.outcome = 'TECHNICAL_BLOCKED'
                  AND (decision.decided_at IS NULL OR decision.decided_at <= latest.reviewed_at)
                  AND (state.current_generation IS NULL OR state.current_generation <= grp.target_generation)
                GROUP BY latest.hard_block_codes ORDER BY 1
                """).query(String.class).list());
        result.put("openTechnicalCodes", db.sql("""
                SELECT stage || ':' || code || '=' || count(*) FROM (
                    SELECT 'HYDRATION' AS stage, coalesce(last_error_code, 'UNKNOWN') AS code
                    FROM causal_open_candidate_intake WHERE processing_state='FAILED'
                    UNION ALL
                    SELECT 'ANALYSIS', coalesce(last_error_code, 'UNKNOWN')
                    FROM causal_open_hypothesis_work WHERE status='FAILED'
                    UNION ALL
                    SELECT 'REVIEW', coalesce(last_error_code, 'UNKNOWN')
                    FROM causal_open_model_review_work WHERE status='FAILED'
                    UNION ALL
                    SELECT 'OUTBOX', coalesce(last_error, 'UNKNOWN')
                    FROM outbox_events WHERE status='FAILED'
                ) failures GROUP BY stage, code ORDER BY 1
                """).query(String.class).list());
        result.put(
                "openReviewFailureDiagnostics",
                db.sql("""
                SELECT review_id,tier,last_error_code,last_error_stage,last_error_detail
                FROM causal_open_model_review_work
                WHERE status='FAILED'
                ORDER BY registered_at,review_id LIMIT 250
                """)
                        .query((row, rowNumber) -> {
                            var item = new LinkedHashMap<String, Object>();
                            item.put(
                                    "reviewId",
                                    row.getObject("review_id", UUID.class).toString());
                            item.put("tier", row.getString("tier"));
                            item.put("code", row.getString("last_error_code"));
                            var stage = row.getString("last_error_stage");
                            if (stage != null) item.put("failureStage", stage);
                            var detail = row.getString("last_error_detail");
                            if (detail != null) item.put("safeDetail", detail);
                            return Map.copyOf(item);
                        })
                        .list());
        return Map.copyOf(result);
    }

    private static List<Map<String, Object>> affectedTechnicalFailures(JdbcClient db) {
        return db.sql("""
                WITH latest_technical AS (
                    SELECT DISTINCT ON (review.hypothesis_id)
                           review.review_id,review.hypothesis_id,review.outcome,review.reviewed_at,
                           review.analysis_id,review.model_tier,review.hard_block_codes
                    FROM causal_model_reviews review
                    ORDER BY review.hypothesis_id,review.reviewed_at DESC,review.review_id DESC)
                SELECT stage, code, tier, reference_id, source_id, target_id FROM (
                    SELECT 'LEGACY_ANALYSIS' AS stage,
                           coalesce(pair.last_error_code, grp.last_error_code, 'UNKNOWN') AS code,
                           NULL::text AS tier, pair.candidate_id::text AS reference_id,
                           candidate.source_event_id::text AS source_id,
                           candidate.target_event_id::text AS target_id
                    FROM causal_target_state state
                    JOIN causal_target_groups grp ON grp.group_id = state.current_group_id
                    JOIN causal_group_pairs pair ON pair.group_id = grp.group_id AND pair.status='FAILED'
                    JOIN causal_candidates candidate ON candidate.candidate_id=pair.candidate_id
                    UNION ALL
                    SELECT 'HYDRATION', coalesce(intake.last_error_code, 'UNKNOWN'), NULL::text,
                           intake.candidate_id::text,
                           CASE WHEN intake.source_endpoint->>'kind'='EVENT'
                                THEN intake.source_endpoint->>'eventId'
                                ELSE 'mention:' || (intake.source_endpoint->>'endpointId') END,
                           CASE WHEN intake.target_endpoint->>'kind'='EVENT'
                                THEN intake.target_endpoint->>'eventId'
                                ELSE 'mention:' || (intake.target_endpoint->>'endpointId') END
                    FROM causal_open_candidate_intake intake WHERE intake.processing_state='FAILED'
                    UNION ALL
                    SELECT 'ANALYSIS', coalesce(work.last_error_code, 'UNKNOWN'), NULL::text,
                           work.hypothesis_id::text,
                           CASE WHEN source.endpoint_kind='EVENT' THEN source.event_id::text
                                ELSE 'mention:' || source.endpoint_id::text END,
                           CASE WHEN target.endpoint_kind='EVENT' THEN target.event_id::text
                                ELSE 'mention:' || target.endpoint_id::text END
                    FROM causal_open_hypothesis_work work
                    JOIN causal_open_hypothesis_versions version
                      ON version.hypothesis_id=work.hypothesis_id
                     AND version.hypothesis_version=work.hypothesis_version
                    JOIN causal_endpoint_snapshots source
                      ON source.snapshot_fingerprint=version.source_endpoint_snapshot_fingerprint
                    JOIN causal_endpoint_snapshots target
                      ON target.snapshot_fingerprint=version.target_endpoint_snapshot_fingerprint
                    WHERE work.status='FAILED'
                    UNION ALL
                    SELECT 'REVIEW', coalesce(work.last_error_code, 'UNKNOWN'), work.tier,
                           work.review_id::text,
                           CASE WHEN source.endpoint_kind='EVENT' THEN source.event_id::text
                                ELSE 'mention:' || source.endpoint_id::text END,
                           CASE WHEN target.endpoint_kind='EVENT' THEN target.event_id::text
                                ELSE 'mention:' || target.endpoint_id::text END
                    FROM causal_open_model_review_work work
                    JOIN causal_open_hypothesis_versions version
                      ON version.hypothesis_id=work.hypothesis_id
                     AND version.hypothesis_version=work.hypothesis_version
                    JOIN causal_endpoint_snapshots source
                      ON source.snapshot_fingerprint=version.source_endpoint_snapshot_fingerprint
                    JOIN causal_endpoint_snapshots target
                      ON target.snapshot_fingerprint=version.target_endpoint_snapshot_fingerprint
                    WHERE work.status='FAILED'
                    UNION ALL
                    SELECT 'MODEL_REVIEW',coalesce((
                               SELECT string_agg(code,',' ORDER BY code)
                               FROM jsonb_array_elements_text(latest.hard_block_codes) AS code
                           ),'UNKNOWN'),latest.model_tier,latest.review_id::text,
                           analysis.source_event_id::text,analysis.target_event_id::text
                    FROM latest_technical latest
                    JOIN relation_hypotheses hypothesis ON hypothesis.hypothesis_id=latest.hypothesis_id
                    JOIN causal_analysis_results analysis ON analysis.analysis_id=latest.analysis_id
                    JOIN causal_target_groups grp ON grp.group_id=analysis.group_id
                    LEFT JOIN causal_target_state state ON state.target_event_id=grp.target_event_id
                    LEFT JOIN causal_decisions decision ON decision.decision_id=hypothesis.latest_decision_id
                    WHERE latest.outcome='TECHNICAL_BLOCKED'
                      AND (decision.decided_at IS NULL OR decision.decided_at<=latest.reviewed_at)
                      AND (state.current_generation IS NULL OR state.current_generation<=grp.target_generation)
                ) failures
                ORDER BY stage, reference_id LIMIT 250
                """)
                .query((row, rowNumber) -> {
                    var item = new LinkedHashMap<String, Object>();
                    item.put("stage", row.getString("stage"));
                    item.put("code", row.getString("code"));
                    var tier = row.getString("tier");
                    if (tier != null) item.put("tier", tier);
                    item.put("referenceId", row.getString("reference_id"));
                    item.put("sourceEndpoint", row.getString("source_id"));
                    item.put("targetEndpoint", row.getString("target_id"));
                    return Map.copyOf(item);
                })
                .list();
    }

    private static long count(JdbcClient db, String sql) {
        return db.sql(sql).query(Long.class).single();
    }
}
