package dev.vlfors.chainnews;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiPredicate;

/** Open-world audit: unlabelled accepts are classified, never silently allowed or presumed false. */
final class CausalBenchmarkUnexpectedAcceptedClassifier {
    private CausalBenchmarkUnexpectedAcceptedClassifier() {}

    static Result classify(
            CausalBenchmarkGoldEquivalence.AcceptedAudit audit,
            List<? extends Map<String, Object>> pairRows,
            BiPredicate<String, String> groundedEvidence) {
        var pathLegs = confirmedPathLegs(pairRows);
        var valid = new ArrayList<Map<String, Object>>();
        var unresolved = new ArrayList<Map<String, Object>>();
        var falsePositives = new ArrayList<Map<String, Object>>();
        var cases = new ArrayList<Map<String, Object>>();
        for (var accepted : audit.unexpected()) {
            var row = new LinkedHashMap<String, Object>(accepted);
            var source = String.valueOf(accepted.get("source"));
            var target = String.valueOf(accepted.get("target"));
            var key = source + ">" + target;
            var frozen = String.valueOf(accepted.getOrDefault("frozenExpectedDecision", ""));
            row.put("automaticAllowanceCreated", false);
            if ("NOT_ACCEPT".equals(frozen) || "DEFER".equals(frozen)) {
                row.put("classification", "FROZEN_EXPECTATION_VIOLATION");
                row.put("auditState", "FALSE_POSITIVE");
                falsePositives.add(immutableCopy(row));
            } else if (pathLegs.contains(key)) {
                row.put("classification", "CONFIRMED_INTERMEDIATE_PATH_LEG");
                row.put("auditState", "SUPPORTED_AUXILIARY");
                valid.add(immutableCopy(row));
            } else if (!source.startsWith("mention:")
                    && !target.startsWith("mention:")
                    && groundedEvidence.test(source, target)) {
                row.put("classification", "GROUNDED_AUXILIARY_RELATION");
                row.put("auditState", "SUPPORTED_AUXILIARY");
                valid.add(immutableCopy(row));
            } else {
                row.put("classification", "UNLABELLED_RELATION_REQUIRES_REVIEW");
                row.put("auditState", "UNRESOLVED");
                unresolved.add(immutableCopy(row));
            }
            cases.add(immutableCopy(row));
        }
        var outcome = !falsePositives.isEmpty()
                ? "FAILED_FALSE_POSITIVES"
                : !unresolved.isEmpty() ? "BLOCKED_UNRESOLVED_ACCEPTS" : "PASSED";
        var report = new LinkedHashMap<String, Object>();
        report.put("contract", "unexpected-accepted-audit-v2");
        report.put("outcome", outcome);
        report.put("policy", "OPEN_WORLD_CLASSIFICATION_NO_AUTOMATIC_ALLOWLIST_NO_THRESHOLD_WEAKENING");
        report.put("unexpectedAcceptCount", cases.size());
        report.put(
                "uniqueUnexpectedPairCount",
                cases.stream()
                        .map(row -> row.get("source") + ">" + row.get("target"))
                        .distinct()
                        .count());
        report.put("supportedAuxiliaryCount", valid.size());
        report.put("unresolvedCount", unresolved.size());
        report.put("falsePositiveCount", falsePositives.size());
        report.put("incidentalAcceptCount", audit.incidental().size());
        report.put("cases", List.copyOf(cases));
        report.put("supportedAuxiliaryCases", List.copyOf(valid));
        report.put("unresolvedCases", List.copyOf(unresolved));
        report.put("falsePositiveCases", List.copyOf(falsePositives));
        report.put("incidentalCases", audit.incidental());
        return new Result(Map.copyOf(report), List.copyOf(valid), List.copyOf(unresolved), List.copyOf(falsePositives));
    }

    private static Set<String> confirmedPathLegs(List<? extends Map<String, Object>> pairRows) {
        var result = new LinkedHashSet<String>();
        for (var row : pairRows) {
            if (!(row.get("finalPathAudit") instanceof Map<?, ?> audit)) continue;
            collectConfirmed(result, audit.get("legs"));
            if (audit.get("alternativePaths") instanceof Collection<?> alternatives) {
                for (var alternative : alternatives) {
                    if (alternative instanceof Map<?, ?> path) collectConfirmed(result, path.get("legs"));
                }
            }
        }
        return Set.copyOf(result);
    }

    private static void collectConfirmed(Set<String> result, Object raw) {
        if (!(raw instanceof Collection<?> legs)) return;
        for (var item : legs) {
            if (!(item instanceof Map<?, ?> leg)) continue;
            var status = String.valueOf(leg.get("evidenceStatus"));
            if (!"CONFIRMED".equals(status) && !"CONFIRMED_BY_FINAL_REVIEW".equals(status)) continue;
            result.add(leg.get("causeEventId") + ">" + leg.get("effectEventId"));
        }
    }

    /** Accepted-relation diagnostics legitimately contain null for an unknown type or missing statement. */
    private static Map<String, Object> immutableCopy(Map<String, Object> row) {
        return Collections.unmodifiableMap(new LinkedHashMap<>(row));
    }

    record Result(
            Map<String, Object> report,
            List<Map<String, Object>> supportedAuxiliary,
            List<Map<String, Object>> unresolved,
            List<Map<String, Object>> falsePositives) {}
}
