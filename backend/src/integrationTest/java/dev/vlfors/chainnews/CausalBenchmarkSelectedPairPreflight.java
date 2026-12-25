package dev.vlfors.chainnews;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/** Checks the pairs actually selected for paid work, rather than all theoretical event combinations. */
final class CausalBenchmarkSelectedPairPreflight {
    static final int DEFAULT_SUCCESS_PERCENT = 80;

    private CausalBenchmarkSelectedPairPreflight() {}

    enum SelectionExpectation {
        REQUIRED,
        FORBIDDEN,
        OPTIONAL
    }

    record ExpectedPair(
            String id,
            String expectedDecision,
            String minimumStage,
            Set<String> aliases,
            SelectionExpectation selectionExpectation) {
        ExpectedPair {
            aliases = Set.copyOf(aliases);
        }

        ExpectedPair(String id, String expectedDecision, String minimumStage, Set<String> aliases) {
            this(
                    id,
                    expectedDecision,
                    minimumStage,
                    aliases,
                    "NOT_ACCEPT".equals(expectedDecision)
                            ? SelectionExpectation.FORBIDDEN
                            : ("CANDIDATE".equals(minimumStage) || "REVIEW".equals(minimumStage))
                                    ? SelectionExpectation.REQUIRED
                                    : SelectionExpectation.OPTIONAL);
        }
    }

    static Map<String, Object> evaluate(
            List<ExpectedPair> expected, Set<String> selected, Set<String> incidentalAllowances) {
        return evaluate(expected, selected, incidentalAllowances, DEFAULT_SUCCESS_PERCENT);
    }

    static Map<String, Object> evaluate(
            List<ExpectedPair> expected, Set<String> selected, Set<String> incidentalAllowances, int successPercent) {
        if (successPercent < 0 || successPercent > 100) {
            throw new IllegalArgumentException("successPercent must be between 0 and 100");
        }
        var required = new ArrayList<ExpectedPair>();
        var allowed = new LinkedHashSet<String>(incidentalAllowances);
        var forbidden = new LinkedHashMap<String, List<String>>();
        for (var pair : expected) {
            if (pair.selectionExpectation() == SelectionExpectation.FORBIDDEN) {
                for (var alias : pair.aliases()) {
                    forbidden
                            .computeIfAbsent(alias, ignored -> new ArrayList<>())
                            .add(pair.id());
                }
                continue;
            }
            allowed.addAll(pair.aliases());
            if (pair.selectionExpectation() == SelectionExpectation.REQUIRED) {
                required.add(pair);
            }
        }

        var deviations = new ArrayList<Map<String, Object>>();
        var warnings = new ArrayList<Map<String, Object>>();
        var matchedRequired = new ArrayList<String>();
        var matchedForbidden = new ArrayList<String>();
        for (var pair : required) {
            if (pair.aliases().stream().anyMatch(selected::contains)) {
                matchedRequired.add(pair.id());
            } else {
                deviations.add(problem(
                        "MISSING_REQUIRED_SELECTED_PAIR", pair.id(), "none of the grounded aliases was selected"));
            }
        }
        for (var key : new TreeSet<>(selected)) {
            var forbiddenPairs = forbidden.get(key);
            if (forbiddenPairs != null) {
                deviations.add(problem("FORBIDDEN_SELECTED_PAIR", String.join(",", forbiddenPairs), key));
            } else if (!allowed.contains(key)) {
                warnings.add(problem("UNLABELED_SELECTED_PAIR", "candidate-manifest", key));
            }
        }

        for (var pair : expected) {
            if (pair.selectionExpectation() != SelectionExpectation.FORBIDDEN) continue;
            if (pair.aliases().stream().noneMatch(selected::contains)) matchedForbidden.add(pair.id());
        }

        var expectedCount = required.size()
                + Math.toIntExact(expected.stream()
                        .filter(pair -> pair.selectionExpectation() == SelectionExpectation.FORBIDDEN)
                        .count());
        var matchedCount = matchedRequired.size() + matchedForbidden.size();
        var scorePercent = expectedCount == 0 ? 100 : (int) (matchedCount * 100 / expectedCount);
        var passed = expectedCount == 0 || matchedCount * 100 >= expectedCount * successPercent;

        var report = new LinkedHashMap<String, Object>();
        report.put("outcome", passed ? "PASSED" : "FAILED");
        report.put("successThresholdPercent", successPercent);
        report.put("matchedExpectationCount", matchedCount);
        report.put("expectedExpectationCount", expectedCount);
        report.put("expectationScorePercent", scorePercent);
        report.put("selectedPairCount", selected.size());
        report.put("selectedPairs", List.copyOf(new TreeSet<>(selected)));
        report.put("requiredPairIds", required.stream().map(ExpectedPair::id).toList());
        report.put("matchedRequiredPairIds", List.copyOf(matchedRequired));
        report.put("matchedForbiddenPairIds", List.copyOf(matchedForbidden));
        report.put("incidentalAllowanceCount", incidentalAllowances.size());
        report.put("warnings", List.copyOf(warnings));
        report.put("deviations", List.copyOf(deviations));
        report.put("problems", passed ? List.of() : List.copyOf(deviations));
        return Map.copyOf(report);
    }

    private static Map<String, Object> problem(String code, String where, String detail) {
        return Map.of("code", code, "where", where, "detail", detail);
    }
}
