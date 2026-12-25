package dev.vlfors.chainnews;

import org.springframework.jdbc.core.simple.JdbcClient;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Versioned REL-128 registry of every queue that can still change a benchmark result. */
final class BenchmarkActivity {
    static final String VERSION = "benchmark-activity-v4-review-application";

    private static final List<Stage> STAGES = List.of(
            new Stage("OUTBOX", """
                    SELECT count(*) FROM outbox_events
                    WHERE (status='PENDING' AND available_at <= CURRENT_TIMESTAMP)
                       OR (status='IN_PROGRESS' AND locked_until <= CURRENT_TIMESTAMP)
                    """, """
                    SELECT count(*) FROM outbox_events
                    WHERE (status='PENDING' AND available_at > CURRENT_TIMESTAMP)
                       OR (status='IN_PROGRESS' AND locked_until > CURRENT_TIMESTAMP)
                    """),
            new Stage("LEGACY_ANALYSIS", """
                    SELECT count(*) FROM causal_target_groups grp
                    JOIN causal_target_state state ON state.current_group_id=grp.group_id
                    WHERE ((grp.status='READY' AND grp.available_at <= CURRENT_TIMESTAMP)
                       OR (grp.status='CLAIMED' AND grp.claimed_until < CURRENT_TIMESTAMP))
                      AND (EXISTS (SELECT 1 FROM causal_group_pairs pair
                                   WHERE pair.group_id=grp.group_id AND pair.status='PENDING'
                                     AND (EXISTS (SELECT 1 FROM causal_hypothesis_bindings binding
                                                  WHERE binding.candidate_id=pair.candidate_id
                                                    AND binding.lifecycle_version=pair.lifecycle_version
                                                    AND binding.evaluation_fingerprint=pair.evaluation_fingerprint
                                                    AND binding.target_generation <= grp.target_generation)
                                          OR NOT EXISTS (SELECT 1 FROM causal_analysis_candidates candidate
                                                         WHERE candidate.candidate_id=pair.candidate_id
                                                           AND candidate.lifecycle_version=pair.lifecycle_version
                                                           AND candidate.evaluation_fingerprint=pair.evaluation_fingerprint
                                                           AND candidate.status='ACTIVE')))
                           OR NOT EXISTS (SELECT 1 FROM causal_group_pairs pair
                                          WHERE pair.group_id=grp.group_id AND pair.status='PENDING'))
                    """, """
                    SELECT count(*) FROM causal_target_groups grp
                    WHERE grp.status IN ('READY','CLAIMED')
                      AND NOT EXISTS (
                          SELECT 1 FROM causal_target_state state
                          WHERE state.current_group_id=grp.group_id
                            AND ((grp.status='READY' AND grp.available_at <= CURRENT_TIMESTAMP)
                              OR (grp.status='CLAIMED' AND grp.claimed_until < CURRENT_TIMESTAMP))
                            AND (EXISTS (SELECT 1 FROM causal_group_pairs pair
                                         WHERE pair.group_id=grp.group_id AND pair.status='PENDING'
                                           AND (EXISTS (SELECT 1 FROM causal_hypothesis_bindings binding
                                                        WHERE binding.candidate_id=pair.candidate_id
                                                          AND binding.lifecycle_version=pair.lifecycle_version
                                                          AND binding.evaluation_fingerprint=pair.evaluation_fingerprint
                                                          AND binding.target_generation <= grp.target_generation)
                                                OR NOT EXISTS (SELECT 1 FROM causal_analysis_candidates candidate
                                                               WHERE candidate.candidate_id=pair.candidate_id
                                                                 AND candidate.lifecycle_version=pair.lifecycle_version
                                                                 AND candidate.evaluation_fingerprint=pair.evaluation_fingerprint
                                                                 AND candidate.status='ACTIVE')))
                                 OR NOT EXISTS (SELECT 1 FROM causal_group_pairs pair
                                                WHERE pair.group_id=grp.group_id AND pair.status='PENDING')))
                    """),
            new Stage("LEGACY_REVIEW", """
                    SELECT count(*) FROM causal_model_review_work
                    WHERE (status='PENDING' AND available_at <= CURRENT_TIMESTAMP)
                       OR (status='CLAIMED' AND claimed_until < CURRENT_TIMESTAMP)
                    """, """
                    SELECT count(*) FROM causal_model_review_work
                    WHERE (status='PENDING' AND available_at > CURRENT_TIMESTAMP)
                       OR (status='CLAIMED' AND claimed_until >= CURRENT_TIMESTAMP)
                    """),
            new Stage("REVIEW_APPLICATION", """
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
                    """, "SELECT 0"),
            new Stage("CANDIDATE_REFRESH", """
                    SELECT count(*) FROM candidate_target_state
                    WHERE dirty_revision > processed_revision
                      AND dirty_not_before <= CURRENT_TIMESTAMP
                      AND next_attempt_at <= CURRENT_TIMESTAMP
                    """, """
                    SELECT count(*) FROM candidate_target_state
                    WHERE dirty_revision > processed_revision
                      AND (dirty_not_before > CURRENT_TIMESTAMP OR next_attempt_at > CURRENT_TIMESTAMP)
                    """),
            new Stage("IMPACT_SIGNATURE", """
                    SELECT count(*) FROM impact_signature_jobs
                    WHERE status IN ('PENDING','RETRY') AND available_at <= CURRENT_TIMESTAMP
                    """, """
                    SELECT count(*) FROM impact_signature_jobs
                    WHERE status IN ('PENDING','RETRY') AND available_at > CURRENT_TIMESTAMP
                    """),
            new Stage("OPEN_HYDRATION", """
                    SELECT count(*) FROM causal_open_candidate_intake
                    WHERE status='ACTIVE' AND (
                        (processing_state='AWAITING_ENDPOINT_SNAPSHOT' AND available_at <= CURRENT_TIMESTAMP)
                        OR (processing_state='HYDRATING' AND claimed_until < CURRENT_TIMESTAMP))
                    """, """
                    SELECT count(*) FROM causal_open_candidate_intake
                    WHERE status='ACTIVE' AND (
                        (processing_state='AWAITING_ENDPOINT_SNAPSHOT' AND available_at > CURRENT_TIMESTAMP)
                        OR (processing_state='HYDRATING' AND claimed_until >= CURRENT_TIMESTAMP))
                    """),
            new Stage("OPEN_ANALYSIS", """
                    SELECT count(*) FROM causal_open_hypothesis_work
                    WHERE (status='READY' AND available_at <= CURRENT_TIMESTAMP)
                       OR (status='CLAIMED' AND claimed_until < CURRENT_TIMESTAMP)
                    """, """
                    SELECT count(*) FROM causal_open_hypothesis_work
                    WHERE (status='READY' AND available_at > CURRENT_TIMESTAMP)
                       OR (status='CLAIMED' AND claimed_until >= CURRENT_TIMESTAMP)
                    """),
            new Stage("OPEN_REVIEW", """
                    SELECT count(*) FROM causal_open_model_review_work
                    WHERE (status='READY' AND available_at <= CURRENT_TIMESTAMP)
                       OR (status='CLAIMED' AND claimed_until < CURRENT_TIMESTAMP)
                    """, """
                    SELECT count(*) FROM causal_open_model_review_work
                    WHERE (status='READY' AND available_at > CURRENT_TIMESTAMP)
                       OR (status='CLAIMED' AND claimed_until >= CURRENT_TIMESTAMP)
                    """));

    private BenchmarkActivity() {}

    record StageSnapshot(long runnable, long leased) {}

    record Snapshot(
            long runnable, long leased, Progress progress, Map<String, StageSnapshot> stages, String contractVersion) {}

    /** Monotonic material completions; queue fan-out may increase backlog while these advance. */
    record Progress(
            long outboxPublished,
            long candidateProcessedRevisions,
            long legacyGroupsTerminal,
            long legacyAnalyses,
            long legacyReviewsTerminal,
            long openHydrated,
            long openAnalysesTerminal,
            long openReviewsTerminal,
            long openDecisions) {}

    static Snapshot read(JdbcClient db) {
        var stages = new LinkedHashMap<String, StageSnapshot>();
        long runnable = 0;
        long leased = 0;
        for (var stage : STAGES) {
            var snapshot = new StageSnapshot(count(db, stage.runnableSql()), count(db, stage.leasedSql()));
            stages.put(stage.name(), snapshot);
            runnable += snapshot.runnable();
            leased += snapshot.leased();
        }
        var progress = new Progress(
                count(db, "SELECT count(*) FROM outbox_events WHERE status='PUBLISHED'"),
                count(db, "SELECT coalesce(sum(processed_revision),0) FROM candidate_target_state"),
                count(
                        db,
                        "SELECT count(*) FROM causal_target_groups WHERE status IN ('COMPLETED','FAILED','SUPERSEDED')"),
                count(db, "SELECT count(*) FROM causal_analysis_results"),
                count(
                        db,
                        "SELECT count(*) FROM causal_model_review_work WHERE status IN ('COMPLETED','FAILED','STALE')"),
                count(
                        db,
                        "SELECT count(*) FROM causal_open_candidate_intake WHERE processing_state IN ('REGISTERED','FAILED')"),
                count(
                        db,
                        "SELECT count(*) FROM causal_open_hypothesis_work WHERE status IN ('COMPLETED','FAILED','STALE')"),
                count(
                        db,
                        "SELECT count(*) FROM causal_open_model_review_work WHERE status IN ('COMPLETED','FAILED','STALE')"),
                count(db, "SELECT count(*) FROM causal_open_decisions"));
        return new Snapshot(runnable, leased, progress, Map.copyOf(stages), VERSION);
    }

    static List<String> registeredStages() {
        return STAGES.stream().map(Stage::name).toList();
    }

    private static long count(JdbcClient db, String sql) {
        return db.sql(sql).query(Long.class).single();
    }

    private record Stage(String name, String runnableSql, String leasedSql) {}
}
