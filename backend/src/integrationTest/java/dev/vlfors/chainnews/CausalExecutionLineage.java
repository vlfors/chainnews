package dev.vlfors.chainnews;

import org.springframework.jdbc.core.simple.JdbcClient;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** REL-106 diagnostic projection. It is read-only and does not participate in admission or lifecycle decisions. */
final class CausalExecutionLineage {
    private CausalExecutionLineage() {}

    static List<Map<String, Object>> read(JdbcClient db) {
        return db.sql("""
                SELECT grp.target_generation, grp.group_id, pair.candidate_id, analysis.analysis_id,
                       request.request_id, claim.claim_attempt_id, claim.parent_claim_attempt_id,
                       call.call_id AS attempt_id,
                       CASE
                         WHEN call.prompt_version LIKE '%+repair-%' THEN base_call.call_id
                         ELSE parent_call.call_id
                       END AS parent_attempt_id,
                       review.review_id AS result_id,
                       coalesce(analysis.reanalysis_reason, 'NOT_ANALYSED') AS cause_reason,
                       CASE
                         WHEN state.current_group_id = grp.group_id THEN 'CURRENT'
                         WHEN grp.status = 'SUPERSEDED' THEN 'SUPERSEDED'
                         ELSE grp.status
                       END AS actuality_reason,
                       CASE
                         WHEN review_key.reused_from_review_id IS NOT NULL THEN 'REUSED'
                         WHEN call.call_id IS NOT NULL THEN 'FRESH_CALL'
                         WHEN request.request_id IS NOT NULL THEN 'NO_CALL'
                         ELSE 'NO_REVIEW_REQUEST'
                       END AS deduplication_reason,
                       coalesce(review.outcome, call.status, work.status, pair.status) AS result_reason,
                       analysis.pair_fingerprint, review_key.review_key, claim.claim_reason,
                       work.attempt_count AS claim_count, request.review_generation
                FROM causal_target_groups grp
                JOIN causal_group_pairs pair ON pair.group_id = grp.group_id
                LEFT JOIN causal_target_state state ON state.target_event_id = grp.target_event_id
                LEFT JOIN causal_analysis_results analysis
                  ON analysis.group_id = pair.group_id AND analysis.candidate_id = pair.candidate_id
                LEFT JOIN causal_model_review_requests request ON request.analysis_id = analysis.analysis_id
                LEFT JOIN causal_model_review_work work ON work.request_id = request.request_id
                LEFT JOIN LATERAL (
                    SELECT attempt.* FROM causal_model_review_claim_attempts attempt
                    WHERE attempt.request_id = request.request_id
                    ORDER BY attempt.attempt_number DESC LIMIT 1
                ) claim ON TRUE
                LEFT JOIN causal_model_review_calls call ON call.request_id = request.request_id
                LEFT JOIN causal_model_review_calls base_call
                  ON base_call.request_id = call.request_id
                 AND call.prompt_version LIKE '%+repair-%'
                 AND base_call.prompt_version = split_part(call.prompt_version, '+repair-', 1)
                LEFT JOIN causal_model_review_requests parent_request
                  ON parent_request.request_id = request.redrive_of_request_id
                LEFT JOIN LATERAL (
                    SELECT parent.* FROM causal_model_review_calls parent
                    WHERE parent.request_id = parent_request.request_id
                    ORDER BY parent.started_at DESC, parent.call_id LIMIT 1
                ) parent_call ON TRUE
                LEFT JOIN causal_model_reviews review
                  ON review.analysis_id = analysis.analysis_id
                 AND review.candidate_id = pair.candidate_id
                 AND review.causation_id = request.request_id
                LEFT JOIN causal_model_review_keys review_key ON review_key.review_id = review.review_id
                ORDER BY grp.target_event_id, grp.target_generation, pair.rank, analysis.completed_at,
                         request.review_generation, claim.attempt_number, call.started_at
                """)
                .query((row, number) -> {
                    Map<String, Object> value = new LinkedHashMap<>();
                    value.put("generation", row.getLong("target_generation"));
                    value.put("groupId", row.getObject("group_id"));
                    value.put("pairId", row.getObject("candidate_id"));
                    value.put("analysisId", row.getObject("analysis_id"));
                    value.put("requestId", row.getObject("request_id"));
                    value.put("claimAttemptId", row.getObject("claim_attempt_id"));
                    value.put("parentClaimAttemptId", row.getObject("parent_claim_attempt_id"));
                    value.put("attemptId", row.getObject("attempt_id"));
                    value.put("parentAttemptId", row.getObject("parent_attempt_id"));
                    value.put("resultId", row.getObject("result_id"));
                    value.put("causeReason", row.getString("cause_reason"));
                    value.put("actualityReason", row.getString("actuality_reason"));
                    value.put("deduplicationReason", row.getString("deduplication_reason"));
                    value.put("resultReason", row.getString("result_reason"));
                    value.put("pairFingerprint", row.getString("pair_fingerprint"));
                    value.put("reviewKey", row.getString("review_key"));
                    value.put("claimReason", row.getString("claim_reason"));
                    value.put("claimCount", row.getObject("claim_count"));
                    value.put("reviewGeneration", row.getObject("review_generation"));
                    return value;
                })
                .list();
    }
}
