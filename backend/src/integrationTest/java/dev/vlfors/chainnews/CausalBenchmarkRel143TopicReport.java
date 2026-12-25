package dev.vlfors.chainnews;

import tools.jackson.databind.JsonNode;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/** Per-topic REL-143 quality, first-loss, call, cost and elapsed-time report. */
final class CausalBenchmarkRel143TopicReport {
    enum Mode {
        SCRIPTED,
        PAID
    }

    private CausalBenchmarkRel143TopicReport() {}

    static Map<String, Object> create(
            JsonNode dataset,
            List<Map<String, Object>> pairRows,
            Map<String, Object> score,
            Map<String, Object> cost,
            String stopReason,
            Duration elapsed,
            Mode mode) {
        if (!CausalBenchmarkRel143Freeze.applies(dataset)) return Map.of();
        var contract = dataset.path("rel143Contract");
        var thresholds = contract.path(mode == Mode.SCRIPTED ? "scriptedThresholdsPerTopic" : "paidThresholdsPerTopic");
        var minimumStrict = thresholds.path("minimumStrictAccuracy").asDouble();
        var minimumImplicit = thresholds.path("minimumImplicitPositiveRecall").asDouble();
        var maximumFalseAccepts = thresholds.path("maximumFalseAccepts").asInt();
        var strictRows = strictRows(score);
        var pairById = index(dataset.path("pairs"));
        var observations = indexRows(pairRows);
        var unexpected = list(score.get("unexpectedAccepted"));
        var topics = new ArrayList<Map<String, Object>>();
        var allPass = "IDLE".equals(stopReason) && unexpected.size() <= maximumFalseAccepts;

        for (var family : contract.path("topicFamilies")) {
            var id = family.path("id").asString();
            var pairIds = values(family.path("pairIds"));
            var results = pairIds.stream()
                    .map(strictRows::get)
                    .filter(Objects::nonNull)
                    .toList();
            var correct = results.stream()
                    .filter(result -> Boolean.TRUE.equals(result.get("correct")))
                    .count();
            var strictRatio = pairIds.isEmpty() ? 0.0 : (double) correct / pairIds.size();
            var implicitIds = pairIds.stream()
                    .filter(pairId -> "IMPLICIT_MECHANISM"
                            .equals(pairById.get(pairId).path("inferenceMode").asString()))
                    .collect(Collectors.toCollection(LinkedHashSet::new));
            var implicitCorrect = implicitIds.stream()
                    .filter(pairId -> {
                        var result = strictRows.get(pairId);
                        return result != null && Boolean.TRUE.equals(result.get("correct"));
                    })
                    .count();
            var implicitRatio = implicitIds.isEmpty() ? 1.0 : (double) implicitCorrect / implicitIds.size();
            var topicPass = results.size() == pairIds.size()
                    && strictRatio >= minimumStrict
                    && implicitRatio >= minimumImplicit
                    && unexpected.size() <= maximumFalseAccepts
                    && "IDLE".equals(stopReason);
            allPass &= topicPass;

            var topic = new LinkedHashMap<String, Object>();
            topic.put("id", id);
            topic.put("articleIds", values(family.path("articleIds")));
            topic.put("pairIds", pairIds);
            topic.put("confusion", confusion(pairIds, pairById, strictRows));
            topic.put("strictAccuracy", metric(correct, pairIds.size()));
            topic.put("implicitPositiveRecall", metric(implicitCorrect, implicitIds.size()));
            topic.put("firstLossCounts", firstLossCounts(results));
            topic.put("lossFunnel", lossFunnel(pairIds, pairById, observations, strictRows, stopReason));
            topic.put("attributedDecisionCalls", attributedDecisionCalls(pairIds, observations));
            topic.put("pairDecisionEstimatedUsd", attributedPairCost(pairIds, observations));
            topic.put("sharedRunCostStatus", String.valueOf(cost.getOrDefault("costStatus", "UNKNOWN")));
            topic.put(
                    "sharedRunEstimatedUsd",
                    cost.get("estimatedUsd") == null ? "UNAVAILABLE" : cost.get("estimatedUsd"));
            topic.put(
                    "costAttribution",
                    "PAIR_DECISIONS_ATTRIBUTED; EXTRACTION/EMBEDDING/SHARED_WORK_REPORTED_AT_RUN_LEVEL");
            topic.put("sharedRunElapsedMillis", elapsed.toMillis());
            topic.put("timeAttribution", "SHARED_RUN_WINDOW");
            topic.put("gatePass", topicPass);
            topics.add(Map.copyOf(topic));
        }

        var report = new LinkedHashMap<String, Object>();
        report.put("version", "rel-143-topic-report-v1");
        report.put("mode", mode.name());
        report.put("stopReason", stopReason);
        report.put("sharedRunElapsedMillis", elapsed.toMillis());
        report.put("sharedRunCost", cost);
        report.put("crossTopicFalsePositives", unexpected);
        report.put("topics", List.copyOf(topics));
        report.put("gatePass", allPass);
        return Map.copyOf(report);
    }

    private static Map<String, JsonNode> index(JsonNode nodes) {
        var result = new LinkedHashMap<String, JsonNode>();
        nodes.forEach(node -> result.put(node.path("id").asString(), node));
        return result;
    }

    private static Map<String, Map<String, Object>> indexRows(List<Map<String, Object>> rows) {
        var result = new LinkedHashMap<String, Map<String, Object>>();
        rows.forEach(row -> result.put(String.valueOf(row.get("id")), row));
        return result;
    }

    private static Map<String, Map<String, Object>> strictRows(Map<String, Object> score) {
        var result = new LinkedHashMap<String, Map<String, Object>>();
        if (!(score.get("stageMetrics") instanceof Map<?, ?> stages)
                || !(stages.get("strictPairResults") instanceof List<?> rows)) return result;
        for (var value : rows) {
            if (!(value instanceof Map<?, ?> row)) continue;
            var copy = new LinkedHashMap<String, Object>();
            row.forEach((key, item) -> copy.put(String.valueOf(key), item));
            result.put(String.valueOf(copy.get("id")), Map.copyOf(copy));
        }
        return result;
    }

    private static Map<String, Object> confusion(
            Set<String> pairIds, Map<String, JsonNode> pairs, Map<String, Map<String, Object>> results) {
        var table = new LinkedHashMap<String, Integer>();
        for (var pairId : pairIds) {
            var expected = pairs.get(pairId).path("expectedDecision").asString();
            var observed = results.containsKey(pairId)
                    ? String.valueOf(results.get(pairId).get("observedDecision"))
                    : "MISSING";
            table.merge(expected + "->" + observed, 1, Integer::sum);
        }
        return Map.copyOf(table);
    }

    private static Map<String, Integer> firstLossCounts(List<Map<String, Object>> results) {
        var counts = new LinkedHashMap<String, Integer>();
        for (var result : results) {
            var loss = String.valueOf(result.getOrDefault("firstLoss", "MISSING"));
            var separator = loss.indexOf(':');
            var stage = separator < 0 ? loss : loss.substring(0, separator);
            counts.merge(stage, 1, Integer::sum);
        }
        return Map.copyOf(counts);
    }

    private static Map<String, Object> lossFunnel(
            Set<String> pairIds,
            Map<String, JsonNode> pairs,
            Map<String, Map<String, Object>> rows,
            Map<String, Map<String, Object>> strict,
            String stopReason) {
        var explicit = pairIds.stream()
                .filter(id -> pairs.get(id).path("explicitEndToEndClaim").asBoolean())
                .toList();
        var implicit = pairIds.stream()
                .filter(id -> "IMPLICIT_MECHANISM"
                        .equals(pairs.get(id).path("inferenceMode").asString()))
                .toList();
        var retained = pairIds.stream()
                .filter(id -> Boolean.TRUE.equals(value(rows.get(id), "endpointsPresent")))
                .count();
        var propositions = explicit.stream()
                .filter(id -> Boolean.TRUE.equals(value(rows.get(id), "proposition")))
                .count();
        var bindings = explicit.stream()
                .filter(id -> Boolean.TRUE.equals(value(rows.get(id), "candidateBinding")))
                .count();
        var discovered = pairIds.stream()
                .filter(id -> {
                    var result = strict.get(id);
                    return result != null && !"NO_CANDIDATE".equals(result.get("observedStage"));
                })
                .count();
        var mechanisms = implicit.stream()
                .filter(id -> Boolean.TRUE.equals(value(rows.get(id), "groundedMechanism"))
                        || Boolean.TRUE.equals(value(rows.get(id), "finalPathAuditAccepted")))
                .count();
        var reviewedLegs = implicit.stream()
                .filter(id -> Boolean.TRUE.equals(value(rows.get(id), "finalPathAuditAccepted")))
                .count();
        var decisions = pairIds.stream()
                .filter(id -> {
                    var result = strict.get(id);
                    return result != null
                            && Set.of("ACCEPT", "PATH_CONFIRMED", "REJECT", "ABSENT", "DEFER")
                                    .contains(String.valueOf(result.get("observedDecision")));
                })
                .count();
        var funnel = new LinkedHashMap<String, Object>();
        funnel.put("mentionExtraction", metric(retained, pairIds.size()));
        funnel.put("propositionExtraction", metric(propositions, explicit.size()));
        funnel.put("endpointBinding", metric(bindings, explicit.size()));
        funnel.put("pairDiscovery", metric(discovered, pairIds.size()));
        funnel.put("mechanismNomination", metric(mechanisms, implicit.size()));
        funnel.put("legReview", metric(reviewedLegs, implicit.size()));
        funnel.put("finalDecision", metric(decisions, pairIds.size()));
        funnel.put("quiescence", metric("IDLE".equals(stopReason) ? 1 : 0, 1));
        return Map.copyOf(funnel);
    }

    private static long attributedDecisionCalls(Set<String> pairIds, Map<String, Map<String, Object>> rows) {
        long calls = 0;
        for (var pairId : pairIds) {
            var row = rows.get(pairId);
            if (row == null) continue;
            var best = row.get("best") instanceof Map<?, ?> value ? value : Map.of();
            if (best.get("analysis") != null) calls++;
            if (best.get("reviewDetails") instanceof List<?> reviews) calls += reviews.size();
        }
        return calls;
    }

    private static double attributedPairCost(Set<String> pairIds, Map<String, Map<String, Object>> rows) {
        double total = 0;
        for (var pairId : pairIds) {
            var row = rows.get(pairId);
            if (row != null && row.get("costUsd") instanceof Number cost) total += cost.doubleValue();
        }
        return total;
    }

    private static Object value(Map<String, Object> row, String key) {
        if (row == null) return null;
        if (row.containsKey(key)) return row.get(key);
        return row.get("best") instanceof Map<?, ?> best ? best.get(key) : null;
    }

    private static Map<String, Object> metric(long correct, long total) {
        var metric = new LinkedHashMap<String, Object>();
        metric.put("correct", correct);
        metric.put("total", total);
        metric.put("fraction", correct + "/" + total);
        metric.put("ratio", total == 0 ? 1.0 : (double) correct / total);
        return Map.copyOf(metric);
    }

    private static LinkedHashSet<String> values(JsonNode values) {
        var result = new LinkedHashSet<String>();
        values.forEach(value -> result.add(value.asString()));
        return result;
    }

    private static List<?> list(Object value) {
        return value instanceof List<?> list ? list : List.of();
    }
}
