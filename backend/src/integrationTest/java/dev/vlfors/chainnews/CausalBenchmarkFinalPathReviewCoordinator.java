package dev.vlfors.chainnews;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/** Runs review/rerank rounds against one immutable final graph snapshot until no new work remains. */
final class CausalBenchmarkFinalPathReviewCoordinator {
    private CausalBenchmarkFinalPathReviewCoordinator() {}

    static Outcome execute(CausalBenchmarkFinalPathAudit initialAudit, PairRows pairRows, RoundExecutor executor) {
        Objects.requireNonNull(initialAudit);
        Objects.requireNonNull(pairRows);
        Objects.requireNonNull(executor);
        var audit = initialAudit;
        var rows = List.copyOf(pairRows.read(audit));
        var rounds = new ArrayList<CausalBenchmarkFinalPathReviewExecutor.Execution>();
        var fingerprints = new HashSet<String>();
        String stopReason = null;
        for (int round = 1; ; round++) {
            var batch = CausalBenchmarkFinalPathAudit.reservationReviewBatch(rows);
            if (!batch.required()) break;
            if (!fingerprints.add(batch.fingerprint())) {
                stopReason = "FINAL_PATH_REVIEW_NO_PROGRESS";
                break;
            }
            var execution = Objects.requireNonNull(executor.execute(round, batch));
            rounds.add(execution);
            audit = audit.withReviewedLegs(execution.reviewedLegs());
            rows = List.copyOf(pairRows.read(audit));
            if (!"COMPLETED".equals(execution.execution()) && !"NOT_REQUIRED".equals(execution.execution())) {
                stopReason = execution.stopReason() == null ? "FINAL_PATH_REVIEW_INCOMPLETE" : execution.stopReason();
                break;
            }
        }
        return new Outcome(audit, rows, aggregate(rounds, stopReason), rounds, stopReason);
    }

    private static CausalBenchmarkFinalPathReviewExecutor.Execution aggregate(
            List<CausalBenchmarkFinalPathReviewExecutor.Execution> rounds, String stopReason) {
        var legs = new TreeMap<String, CausalBenchmarkFinalPathAudit.ReviewLeg>();
        var results = new TreeMap<String, CausalBenchmarkFinalPathReviewExecutor.LegResult>();
        var reviews = new TreeMap<String, CausalBenchmarkFinalPathAudit.ReviewedLeg>();
        var calls = new ArrayList<CausalBenchmarkFinalPathReviewExecutor.ProviderCall>();
        for (var round : rounds) {
            round.batch().legs().forEach(leg -> legs.putIfAbsent(leg.key(), leg));
            round.results().forEach(result -> results.put(result.leg().key(), result));
            round.reviewedLegs().forEach(review -> reviews.put(review.key(), review));
            calls.addAll(round.calls());
        }
        var batch = new CausalBenchmarkFinalPathAudit.ReviewBatch(List.copyOf(legs.values()));
        var execution = rounds.isEmpty() ? "NOT_REQUIRED" : stopReason == null ? "COMPLETED" : "PARTIAL_TECHNICAL_STOP";
        return new CausalBenchmarkFinalPathReviewExecutor.Execution(
                batch,
                execution,
                stopReason,
                List.copyOf(results.values()),
                List.copyOf(reviews.values()),
                List.copyOf(calls));
    }

    @FunctionalInterface
    interface PairRows {
        List<Map<String, Object>> read(CausalBenchmarkFinalPathAudit audit);
    }

    @FunctionalInterface
    interface RoundExecutor {
        CausalBenchmarkFinalPathReviewExecutor.Execution execute(
                int round, CausalBenchmarkFinalPathAudit.ReviewBatch batch);
    }

    record Outcome(
            CausalBenchmarkFinalPathAudit audit,
            List<Map<String, Object>> pairRows,
            CausalBenchmarkFinalPathReviewExecutor.Execution execution,
            List<CausalBenchmarkFinalPathReviewExecutor.Execution> rounds,
            String stopReason) {
        Outcome {
            Objects.requireNonNull(audit);
            pairRows = List.copyOf(pairRows);
            Objects.requireNonNull(execution);
            rounds = List.copyOf(rounds);
        }
    }
}
