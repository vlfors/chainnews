package dev.vlfors.chainnews;

import org.springframework.jdbc.core.simple.JdbcClient;

import java.util.LinkedHashMap;
import java.util.Map;

/** REL-130 report slice: evidence channels and scheduling stages stay separate denominators. */
final class CausalPathContractMetrics {
    private CausalPathContractMetrics() {}

    static Map<String, Object> read(JdbcClient db) {
        var report = new LinkedHashMap<String, Object>();
        report.put("scope", "CURRENT_POSTGRESQL_STATE");
        report.put(
                "directPropositionLinks",
                count(db, "SELECT count(*) FROM candidate_proposition_links WHERE status='ACTIVE'"));
        report.put("savedStepPaths", count(db, "SELECT count(*) FROM mediated_causal_paths WHERE status='ACTIVE'"));
        report.put("legacyClaimLinks", count(db, "SELECT count(*) FROM candidate_claim_links WHERE status='ACTIVE'"));
        report.put("selectedPairs", count(db, """
                SELECT count(*) FROM (
                    SELECT DISTINCT source_event_id,target_event_id FROM candidate_selection_results
                    WHERE selection_status='SELECTED'
                ) selected
                """));
        report.put("assessedPairs", count(db, """
                SELECT count(*) FROM (
                    SELECT DISTINCT source_event_id,target_event_id FROM causal_analysis_results
                ) assessed
                """));
        report.put("selectedAndAssessedPairs", count(db, """
                SELECT count(*) FROM (
                    SELECT DISTINCT selection.source_event_id,selection.target_event_id
                    FROM candidate_selection_results selection
                    JOIN causal_analysis_results analysis
                      ON analysis.source_event_id=selection.source_event_id
                     AND analysis.target_event_id=selection.target_event_id
                    WHERE selection.selection_status='SELECTED'
                ) overlap
                """));
        report.put("selectedNotAssessedPairs", count(db, """
                SELECT count(*) FROM (
                    SELECT DISTINCT selection.source_event_id,selection.target_event_id
                    FROM candidate_selection_results selection
                    WHERE selection.selection_status='SELECTED' AND NOT EXISTS (
                        SELECT 1 FROM causal_analysis_results analysis
                        WHERE analysis.source_event_id=selection.source_event_id
                          AND analysis.target_event_id=selection.target_event_id)
                ) missing
                """));
        report.put(
                "budgetBlockedPairs",
                count(db, "SELECT count(*) FROM causal_group_pairs WHERE status='BUDGET_BLOCKED'"));
        report.put("supportAccounting", "SEPARATE_NO_DOUBLE_COUNT");
        return Map.copyOf(report);
    }

    private static long count(JdbcClient db, String sql) {
        return db.sql(sql).query(Long.class).single();
    }
}
