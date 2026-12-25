package dev.vlfors.chainnews;

import dev.vlfors.chainnews.causality.analysisresults.CausalHypothesisSnapshot;
import dev.vlfors.chainnews.causality.internal.application.analysis.PairAdmission;
import dev.vlfors.chainnews.validation.internal.domain.HypothesisIdentity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.sql.Connection;
import java.sql.DriverManager;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Read-only continuation preflight over explicitly selected open hypotheses. */
public final class CausalBenchmarkPairHistoryPreflight {

    enum Disposition {
        NEW,
        ALREADY_PUBLISHED,
        PRIOR_HISTORY,
        REVALIDATE_MATERIAL_CHANGE,
        COMPARE_MATERIAL,
        INELIGIBLE
    }

    record History(
            UUID relationId,
            String status,
            String changeCause,
            String priorComparableFingerprint,
            String currentComparableFingerprint,
            boolean priorAssessment) {}

    record Entry(
            UUID hypothesisId,
            long version,
            UUID sourceEventId,
            UUID targetEventId,
            String paidWorkKey,
            String materialFingerprint,
            Disposition disposition,
            History history) {}

    private record Candidate(CausalHypothesisSnapshot snapshot, boolean registered) {}

    private record DirectedPair(UUID source, UUID target) {}

    private CausalBenchmarkPairHistoryPreflight() {}

    public static void main(String[] args) throws Exception {
        if (args.length < 2)
            throw new IllegalArgumentException("Expected JDBC URL and one or more open hypothesis UUIDs");
        var ids = Arrays.stream(args).skip(1).map(UUID::fromString).toList();
        var json = JsonMapper.builder().findAndAddModules().build();
        try (var connection = DriverManager.getConnection(
                args[0], requireEnv("CHAINNEWS_POSTGRES_USER"), requireEnv("CHAINNEWS_POSTGRES_PASSWORD"))) {
            connection.setReadOnly(true);
            connection.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
            connection.setAutoCommit(false);
            var db = JdbcClient.create(new SingleConnectionDataSource(connection, true));
            if (!"on"
                    .equals(db.sql("SHOW transaction_read_only")
                            .query(String.class)
                            .single())) {
                throw new IllegalStateException("Pair history preflight requires a read-only transaction");
            }
            var entries = read(db, json, ids);
            System.out.println(json.writerWithDefaultPrettyPrinter().writeValueAsString(entries));
            connection.rollback();
        }
    }

    static List<Entry> read(JdbcClient db, ObjectMapper json, List<UUID> ids) {
        if (ids.isEmpty() || new HashSet<>(ids).size() != ids.size()) {
            throw new IllegalArgumentException("Hypothesis scope must be non-empty and unique");
        }
        var candidates = db.sql("""
                SELECT v.snapshot::text AS snapshot,
                       EXISTS (SELECT 1 FROM causal_open_candidate_intake i WHERE i.hypothesis_id=c.hypothesis_id
                           AND i.status='ACTIVE' AND i.processing_state='REGISTERED') AS registered
                FROM causal_open_hypothesis_current c
                JOIN causal_open_hypothesis_versions v USING(hypothesis_id,hypothesis_version)
                WHERE c.hypothesis_id IN (:ids)
                ORDER BY c.hypothesis_id
                """)
                .param("ids", ids)
                .query((row, number) -> new Candidate(
                        json.readValue(row.getString("snapshot"), CausalHypothesisSnapshot.class),
                        row.getBoolean("registered")))
                .list();
        if (candidates.size() != ids.size())
            throw new IllegalArgumentException("An open hypothesis is missing from the scope");
        var entries = candidates.stream().map(candidate -> entry(db, candidate)).toList();
        var eligibleDirections = new HashSet<DirectedPair>();
        for (var entry : entries) {
            if (entry.disposition() != Disposition.INELIGIBLE
                    && !eligibleDirections.add(new DirectedPair(entry.sourceEventId(), entry.targetEventId()))) {
                throw new IllegalArgumentException("More than one current hypothesis for the same directed pair");
            }
        }
        return entries;
    }

    private static Entry entry(JdbcClient db, Candidate candidate) {
        var snapshot = candidate.snapshot();
        var source = snapshot.source().eventId();
        var target = snapshot.target().eventId();
        var eligible = candidate.registered() && PairAdmission.openAdmissible(snapshot);
        var history = eligible ? history(db, snapshot, source, target) : null;
        return new Entry(
                snapshot.hypothesisId(),
                snapshot.hypothesisVersion(),
                source,
                target,
                snapshot.paidWorkKey(),
                snapshot.materialFingerprint(),
                classify(eligible, history),
                history);
    }

    private static History history(JdbcClient db, CausalHypothesisSnapshot snapshot, UUID source, UUID target) {
        return db.sql("""
                SELECT r.relation_id,r.status,v.change_cause,
                       CASE WHEN approved_open.hypothesis_id=:openHypothesis THEN approved_open.material_fingerprint
                            WHEN approved_open.analysis_id IS NULL THEN approved_analysis.evaluation_fingerprint END AS prior_fp,
                       CASE WHEN approved_open.hypothesis_id=:openHypothesis THEN :material
                            WHEN approved_open.analysis_id IS NULL THEN current_candidate.active_evaluation_fingerprint END AS current_fp,
                       (EXISTS (SELECT 1 FROM causal_decisions seen WHERE seen.hypothesis_id=:canonicalHypothesis)
                        OR EXISTS (SELECT 1 FROM causal_analysis_results seen
                            WHERE seen.source_event_id=:source AND seen.target_event_id=:target
                              AND seen.batch_id IS NOT NULL AND seen.quality_status<>'DETERMINISTIC')
                        OR EXISTS (SELECT 1 FROM causal_open_hypothesis_assessments seen
                            JOIN causal_open_hypothesis_versions old USING(hypothesis_id,hypothesis_version)
                            WHERE old.snapshot #>> '{source,eventId}'=:sourceText
                              AND old.snapshot #>> '{target,eventId}'=:targetText)) AS prior_assessment
                FROM (SELECT CAST(:canonicalHypothesis AS uuid) AS hypothesis_id) scope
                LEFT JOIN event_relations r USING(hypothesis_id)
                LEFT JOIN event_relation_versions v USING(relation_id,relation_version)
                LEFT JOIN causal_decisions accepted ON accepted.decision_id=r.decision_id
                LEFT JOIN causal_analysis_results approved_analysis ON approved_analysis.analysis_id=accepted.analysis_id
                LEFT JOIN causal_candidates current_candidate ON current_candidate.candidate_id=accepted.candidate_id
                    AND current_candidate.source_event_id=:source AND current_candidate.target_event_id=:target
                    AND current_candidate.status='ACTIVE'
                LEFT JOIN (
                    SELECT a.analysis_id,a.hypothesis_id,p.material_fingerprint
                    FROM causal_open_hypothesis_assessments a
                    JOIN causal_open_hypothesis_versions p USING(hypothesis_id,hypothesis_version)
                ) approved_open ON approved_open.analysis_id=accepted.analysis_id
                """)
                .param("source", source)
                .param("target", target)
                .param("sourceText", source.toString())
                .param("targetText", target.toString())
                .param("openHypothesis", snapshot.hypothesisId())
                .param(
                        "canonicalHypothesis",
                        HypothesisIdentity.influence(source, target).hypothesisId())
                .param("material", snapshot.materialFingerprint())
                .query((row, number) -> new History(
                        row.getObject("relation_id", UUID.class),
                        row.getString("status"),
                        row.getString("change_cause"),
                        row.getString("prior_fp"),
                        row.getString("current_fp"),
                        row.getBoolean("prior_assessment")))
                .single();
    }

    static Disposition classify(boolean eligible, History history) {
        if (!eligible) return Disposition.INELIGIBLE;
        Objects.requireNonNull(history);
        if ("ACTIVE".equals(history.status())) return Disposition.ALREADY_PUBLISHED;
        if ("REVOKED".equals(history.status()) && "MATERIAL_CHANGED".equals(history.changeCause())) {
            var previous = history.priorComparableFingerprint();
            var current = history.currentComparableFingerprint();
            return previous != null && current != null && !previous.strip().equals(current.strip())
                    ? Disposition.REVALIDATE_MATERIAL_CHANGE
                    : Disposition.COMPARE_MATERIAL;
        }
        return history.priorAssessment() || history.relationId() != null ? Disposition.PRIOR_HISTORY : Disposition.NEW;
    }

    private static String requireEnv(String name) {
        var value = System.getenv(name);
        if (value == null || value.isBlank())
            throw new IllegalArgumentException("Missing environment variable " + name);
        return value;
    }
}
