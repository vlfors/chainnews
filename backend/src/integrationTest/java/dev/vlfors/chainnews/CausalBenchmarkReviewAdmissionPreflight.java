package dev.vlfors.chainnews;

import dev.vlfors.chainnews.causality.internal.application.analysis.CausalModelEscalationPolicy;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/** Fail-closed persisted invariants checked after Luna and before Terra/Sol are opened. */
final class CausalBenchmarkReviewAdmissionPreflight {
    static final String VERSION = "review-admission-preflight-v1";

    private CausalBenchmarkReviewAdmissionPreflight() {}

    static Map<String, Object> read(JdbcClient db, Instant startedAt) {
        var at = OffsetDateTime.ofInstant(startedAt, ZoneOffset.UTC);
        var activeV4StrongUndetermined = count(db, """
                SELECT count(*)
                FROM causal_model_review_work work
                JOIN causal_model_review_requests request ON request.request_id=work.request_id
                WHERE request.admission_policy_version='review-admission-v4-fact-inference-paths'
                  AND request.admission_outcome='PRIMARY' AND request.admission_priority=60
                  AND work.status IN ('PENDING','CLAIMED','FAILED','BUDGET_BLOCKED')
                """, at, false);
        var missingAnalysis = count(db, """
                SELECT count(*)
                FROM causal_model_review_requests request
                LEFT JOIN causal_analysis_results analysis ON analysis.analysis_id=request.analysis_id
                WHERE request.requested_at >= :started AND analysis.analysis_id IS NULL
                """, at, true);
        var wrongPolicy = count(db, """
                SELECT count(*) FROM causal_model_review_requests
                WHERE requested_at >= :started AND admission_policy_version <> :policy
                """, at, true);
        var duplicates = count(db, """
                SELECT count(*) FROM (
                    SELECT hypothesis_id,input_fingerprint,next_tier,admission_policy_version
                    FROM causal_model_review_requests
                    WHERE requested_at >= :started
                    GROUP BY hypothesis_id,input_fingerprint,next_tier,admission_policy_version
                    HAVING count(*) > 1
                ) duplicate
                """, at, true);
        var pronounAnchors = count(db, """
                SELECT count(*) FROM (
                    SELECT DISTINCT selection.run_id,selection.source_event_id,selection.target_event_id
                    FROM candidate_selection_results selection
                    JOIN candidate_event_entities source_entity
                      ON source_entity.event_id=selection.source_event_id AND source_entity.provisional
                    JOIN candidate_event_entities target_entity
                      ON target_entity.event_id=selection.target_event_id AND target_entity.provisional
                     AND target_entity.entity_id=source_entity.entity_id
                    JOIN entities entity ON entity.id=source_entity.entity_id
                    WHERE selection.created_at >= :started AND selection.selection_status='SELECTED'
                      AND jsonb_exists(selection.reason_codes,'PROVISIONAL_ANCHOR')
                      AND lower(entity.normalized_name) IN (
                          'he','she','him','her','it','they','them','his','hers','its','their','theirs',
                          'himself','herself','itself','themselves')
                ) invalid_anchor
                """, at, true);
        var outcomes = db.sql("""
                SELECT admission_outcome || ':' || admission_priority || ':' || admission_policy_version AS key,
                       count(*) AS amount
                FROM causal_model_review_requests WHERE requested_at >= :started
                GROUP BY admission_outcome,admission_priority,admission_policy_version ORDER BY key
                """)
                .param("started", at)
                .query((row, number) -> Map.entry(row.getString("key"), row.getLong("amount")))
                .list();
        return evaluate(
                activeV4StrongUndetermined,
                missingAnalysis,
                wrongPolicy,
                duplicates,
                pronounAnchors,
                outcomes.stream()
                        .collect(Collectors.toMap(
                                Map.Entry::getKey, Map.Entry::getValue, (left, right) -> left, LinkedHashMap::new)));
    }

    static Map<String, Object> evaluate(
            long activeV4StrongUndetermined,
            long missingAnalysis,
            long wrongPolicy,
            long duplicateLogicalReviews,
            long pronounAnchorPairs,
            Map<String, Long> admissions) {
        var problems = new ArrayList<String>();
        if (activeV4StrongUndetermined > 0) problems.add("ACTIVE_V4_STRONG_UNDETERMINED");
        if (missingAnalysis > 0) problems.add("REVIEW_WITHOUT_ANALYSIS_DETAIL");
        if (wrongPolicy > 0) problems.add("UNEXPECTED_ADMISSION_POLICY");
        if (duplicateLogicalReviews > 0) problems.add("DUPLICATE_LOGICAL_REVIEW");
        if (pronounAnchorPairs > 0) problems.add("PRONOUN_PROVISIONAL_ANCHOR");
        var report = new LinkedHashMap<String, Object>();
        report.put("version", VERSION);
        report.put("outcome", problems.isEmpty() ? "PASSED" : "FAILED");
        report.put("expectedPolicy", CausalModelEscalationPolicy.VERSION);
        report.put("activeV4StrongUndetermined", activeV4StrongUndetermined);
        report.put("reviewWithoutAnalysisDetail", missingAnalysis);
        report.put("unexpectedAdmissionPolicy", wrongPolicy);
        report.put("duplicateLogicalReviews", duplicateLogicalReviews);
        report.put("pronounAnchorPairs", pronounAnchorPairs);
        report.put("admissions", Map.copyOf(admissions));
        report.put("problems", List.copyOf(problems));
        return Collections.unmodifiableMap(report);
    }

    private static long count(JdbcClient db, String sql, OffsetDateTime startedAt, boolean windowed) {
        var query = db.sql(sql);
        if (windowed) query = query.param("started", startedAt);
        if (sql.contains(":policy")) query = query.param("policy", CausalModelEscalationPolicy.VERSION);
        return query.query(Long.class).single();
    }
}
