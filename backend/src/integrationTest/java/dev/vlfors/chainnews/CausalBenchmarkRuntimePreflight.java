package dev.vlfors.chainnews;

import tools.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/** Safety-first validation of actual canonical pairs immediately before paid analysis opens. */
final class CausalBenchmarkRuntimePreflight {
    private CausalBenchmarkRuntimePreflight() {}

    record PairResolution(
            String pairId,
            String expectedDecision,
            List<String> causeEndpointIds,
            List<String> effectEndpointIds,
            List<String> primaryCauseEndpointIds,
            List<String> primaryEffectEndpointIds,
            String preferredCauseEndpointId,
            String preferredEffectEndpointId) {
        PairResolution(
                String pairId,
                String expectedDecision,
                List<String> causeEndpointIds,
                List<String> effectEndpointIds,
                String preferredCauseEndpointId,
                String preferredEffectEndpointId) {
            this(
                    pairId,
                    expectedDecision,
                    causeEndpointIds,
                    effectEndpointIds,
                    causeEndpointIds,
                    effectEndpointIds,
                    preferredCauseEndpointId,
                    preferredEffectEndpointId);
        }
    }

    static Map<String, Object> evaluate(
            JsonNode dataset, List<PairResolution> resolutions, long runtimeMentions, long runtimeCanonicalEvents) {
        var profile = dataset.path("diagnosticProfile");
        var problems = new ArrayList<Map<String, Object>>();
        var deviations = new ArrayList<Map<String, Object>>();
        var warnings = new ArrayList<Map<String, Object>>();
        var resolved = new ArrayList<Map<String, Object>>();
        var keys = new LinkedHashMap<String, List<PairResolution>>();
        for (var resolution : resolutions) {
            var causeSelection = select(
                    resolution.preferredCauseEndpointId(),
                    resolution.primaryCauseEndpointIds(),
                    resolution.causeEndpointIds());
            var effectSelection = select(
                    resolution.preferredEffectEndpointId(),
                    resolution.primaryEffectEndpointIds(),
                    resolution.effectEndpointIds());
            if (causeSelection.outcome() == SelectionOutcome.PREFERRED_OUTSIDE_MATCHES) {
                problems.add(problem(
                        "PREFERRED_CAUSE_ENDPOINT_OUTSIDE_MATCHES",
                        resolution.pairId(),
                        resolution.preferredCauseEndpointId() + " not in " + resolution.causeEndpointIds()));
            } else if (causeSelection.outcome() == SelectionOutcome.AMBIGUOUS) {
                deviations.add(problem(
                        "AMBIGUOUS_CAUSE_ENDPOINT",
                        resolution.pairId(),
                        resolution.causeEndpointIds().toString()));
            }
            if (effectSelection.outcome() == SelectionOutcome.PREFERRED_OUTSIDE_MATCHES) {
                problems.add(problem(
                        "PREFERRED_EFFECT_ENDPOINT_OUTSIDE_MATCHES",
                        resolution.pairId(),
                        resolution.preferredEffectEndpointId() + " not in " + resolution.effectEndpointIds()));
            } else if (effectSelection.outcome() == SelectionOutcome.AMBIGUOUS) {
                deviations.add(problem(
                        "AMBIGUOUS_EFFECT_ENDPOINT",
                        resolution.pairId(),
                        resolution.effectEndpointIds().toString()));
            }
            var cause = causeSelection.endpointId();
            var effect = effectSelection.endpointId();
            if (cause == null || effect == null) continue;
            if (cause.equals(effect)) {
                problems.add(problem("SAME_CANONICAL_EVENT", resolution.pairId(), cause));
                continue;
            }
            var key = cause + ">" + effect;
            keys.computeIfAbsent(key, ignored -> new ArrayList<>()).add(resolution);
            resolved.add(Map.of(
                    "pairId",
                    resolution.pairId(),
                    "runtimePair",
                    key,
                    "expectedDecision",
                    resolution.expectedDecision()));
        }
        for (var entry : keys.entrySet()) {
            if (entry.getValue().size() < 2) continue;
            var pairIds = entry.getValue().stream().map(PairResolution::pairId).toList();
            var decisions = entry.getValue().stream()
                    .map(PairResolution::expectedDecision)
                    .collect(Collectors.toCollection(LinkedHashSet::new));
            problems.add(problem(
                    decisions.size() > 1 ? "CONFLICTING_EXPECTED_DECISIONS" : "DUPLICATE_RUNTIME_PAIR",
                    String.join(",", pairIds),
                    entry.getKey() + " decisions=" + decisions));
        }
        var maxMentions = profile.path("maxRuntimeMentions");
        var maxEvents = profile.path("maxRuntimeCanonicalEvents");
        var directedPairs = runtimeCanonicalEvents * Math.max(0, runtimeCanonicalEvents - 1);
        if (maxMentions.isNumber() && runtimeMentions > maxMentions.asLong()) {
            warnings.add(problem("RUNTIME_MENTION_COUNT_ABOVE_DESIGN", "set", runtimeMentions + ">" + maxMentions));
        }
        if (maxEvents.isNumber() && runtimeCanonicalEvents > maxEvents.asLong()) {
            warnings.add(problem("RUNTIME_EVENT_COUNT_ABOVE_DESIGN", "set", runtimeCanonicalEvents + ">" + maxEvents));
        }
        var totalPairs = dataset.path("pairs").size();
        var minimumCoverageNode = profile.path("minimumOverallStrictAccuracy");
        var minimumCoverage = minimumCoverageNode.isNumber() ? minimumCoverageNode.asDouble() : 1.0;
        var resolvedCoverage = totalPairs == 0 ? 1.0 : (double) resolved.size() / totalPairs;
        if (resolved.size() != totalPairs) {
            deviations.add(problem("UNRESOLVED_GOLD_PAIRS", "set", resolved.size() + "/" + totalPairs));
        }
        if (resolvedCoverage + 1e-12 < minimumCoverage) {
            problems.add(problem(
                    "RESOLVED_PAIR_COVERAGE_BELOW_THRESHOLD",
                    "set",
                    resolved.size() + "/" + totalPairs + " < " + minimumCoverage));
        }
        var report = new LinkedHashMap<String, Object>();
        report.put("outcome", problems.isEmpty() ? "PASSED" : "FAILED");
        report.put("runtimeMentions", runtimeMentions);
        report.put("runtimeCanonicalEvents", runtimeCanonicalEvents);
        report.put("runtimeTheoreticalDirectedEventPairs", directedPairs);
        // Kept for compatibility with existing result readers. This is a theoretical combination count,
        // not the number of candidates selected for paid analysis.
        report.put("runtimeDirectedEventPairs", directedPairs);
        report.put("resolvedPairs", List.copyOf(resolved));
        report.put("resolvedPairCount", resolved.size());
        report.put("totalPairCount", totalPairs);
        report.put("resolvedPairCoverage", resolvedCoverage);
        report.put("minimumResolvedPairCoverage", minimumCoverage);
        report.put("uniqueRuntimePairs", keys.size());
        report.put("warnings", List.copyOf(warnings));
        report.put("deviations", List.copyOf(deviations));
        report.put("problems", List.copyOf(problems));
        return Map.copyOf(report);
    }

    private static Selection select(String preferred, List<String> primaryCandidates, List<String> candidates) {
        var unique = new LinkedHashSet<>(candidates);
        if (preferred != null && !preferred.isBlank()) {
            return unique.contains(preferred)
                    ? new Selection(preferred, SelectionOutcome.SELECTED)
                    : new Selection(null, SelectionOutcome.PREFERRED_OUTSIDE_MATCHES);
        }
        var primary = new LinkedHashSet<>(primaryCandidates);
        primary.retainAll(unique);
        if (primary.size() == 1) return new Selection(primary.iterator().next(), SelectionOutcome.SELECTED);
        if (primary.size() > 1) return new Selection(null, SelectionOutcome.AMBIGUOUS);
        return unique.size() == 1
                ? new Selection(unique.iterator().next(), SelectionOutcome.SELECTED)
                : new Selection(null, SelectionOutcome.AMBIGUOUS);
    }

    private static Map<String, Object> problem(String code, String where, String detail) {
        return Map.of("code", code, "where", where, "detail", detail);
    }

    private enum SelectionOutcome {
        SELECTED,
        AMBIGUOUS,
        PREFERRED_OUTSIDE_MATCHES
    }

    private record Selection(String endpointId, SelectionOutcome outcome) {}
}
