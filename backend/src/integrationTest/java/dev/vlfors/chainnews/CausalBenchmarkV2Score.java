package dev.vlfors.chainnews;

import dev.vlfors.chainnews.causality.internal.application.analysis.BenchmarkCost;
import tools.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * REL-73 scores for one frozen corpus. The numbers are computed from labels fixed in the set and from
 * observations of a run. Precision and recall thresholds are not chosen here; REL-74 records them before a
 * paid approval run.
 */
final class CausalBenchmarkV2Score {
    static final List<Integer> KS = List.of(5, 10, 20);
    static final double STRICT_QUALITY_THRESHOLD = 0.80;
    private static final Set<String> DISCOVERY = Set.of("REPORTED", "SUPPORTED", "HYPOTHESIZED", "UNKNOWN_TIME");
    private static final Set<String> NO_ACCEPT = Set.of("NONE", "REVERSED", "COMMON_CAUSE", "WRONG_BINDING");
    private static final Set<String> REACHED = Set.of("CANDIDATE", "ANALYZED", "DECIDED", "REVIEWED");

    record Observation(
            String pairId,
            String channel,
            Integer rank,
            boolean junk,
            String decision,
            String evidenceLevel,
            boolean active,
            String stage,
            String funnelLoss,
            String tier,
            Double costUsd,
            boolean endpointsPresent,
            boolean propositionPresent,
            String causeEventId,
            String effectEventId,
            boolean canonicalProposition,
            boolean selectedEndpointCompatible,
            boolean groundedMechanism,
            int mechanismStepCount,
            boolean finalPathAuditFound,
            boolean finalPathAuditAccepted,
            boolean candidateBinding) {

        Observation(
                String pairId,
                String channel,
                Integer rank,
                boolean junk,
                String decision,
                String evidenceLevel,
                boolean active,
                String stage,
                String funnelLoss,
                String tier,
                Double costUsd,
                boolean endpointsPresent,
                boolean propositionPresent,
                String causeEventId,
                String effectEventId,
                boolean canonicalProposition,
                boolean selectedEndpointCompatible,
                boolean groundedMechanism,
                int mechanismStepCount,
                boolean finalPathAuditFound,
                boolean finalPathAuditAccepted) {
            this(
                    pairId,
                    channel,
                    rank,
                    junk,
                    decision,
                    evidenceLevel,
                    active,
                    stage,
                    funnelLoss,
                    tier,
                    costUsd,
                    endpointsPresent,
                    propositionPresent,
                    causeEventId,
                    effectEventId,
                    canonicalProposition,
                    selectedEndpointCompatible,
                    groundedMechanism,
                    mechanismStepCount,
                    finalPathAuditFound,
                    finalPathAuditAccepted,
                    canonicalProposition);
        }

        Observation(
                String pairId,
                String channel,
                Integer rank,
                boolean junk,
                String decision,
                String evidenceLevel,
                boolean active,
                String stage,
                String funnelLoss,
                String tier,
                Double costUsd,
                boolean endpointsPresent,
                boolean propositionPresent,
                String causeEventId,
                String effectEventId,
                boolean canonicalProposition,
                boolean selectedEndpointCompatible,
                boolean groundedMechanism,
                int mechanismStepCount,
                boolean finalPathAuditAccepted) {
            this(
                    pairId,
                    channel,
                    rank,
                    junk,
                    decision,
                    evidenceLevel,
                    active,
                    stage,
                    funnelLoss,
                    tier,
                    costUsd,
                    endpointsPresent,
                    propositionPresent,
                    causeEventId,
                    effectEventId,
                    canonicalProposition,
                    selectedEndpointCompatible,
                    groundedMechanism,
                    mechanismStepCount,
                    finalPathAuditAccepted,
                    finalPathAuditAccepted,
                    canonicalProposition);
        }

        Observation(
                String pairId,
                String channel,
                Integer rank,
                boolean junk,
                String decision,
                String evidenceLevel,
                boolean active,
                String stage,
                String funnelLoss,
                String tier,
                Double costUsd,
                boolean endpointsPresent,
                boolean propositionPresent,
                String causeEventId,
                String effectEventId,
                boolean canonicalProposition,
                boolean selectedEndpointCompatible,
                boolean groundedMechanism,
                int mechanismStepCount) {
            this(
                    pairId,
                    channel,
                    rank,
                    junk,
                    decision,
                    evidenceLevel,
                    active,
                    stage,
                    funnelLoss,
                    tier,
                    costUsd,
                    endpointsPresent,
                    propositionPresent,
                    causeEventId,
                    effectEventId,
                    canonicalProposition,
                    selectedEndpointCompatible,
                    groundedMechanism,
                    mechanismStepCount,
                    false,
                    false,
                    canonicalProposition);
        }

        Observation(
                String pairId,
                String channel,
                Integer rank,
                boolean junk,
                String decision,
                String evidenceLevel,
                boolean active,
                String stage,
                String funnelLoss,
                String tier,
                Double costUsd) {
            this(
                    pairId,
                    channel,
                    rank,
                    junk,
                    decision,
                    evidenceLevel,
                    active,
                    stage,
                    funnelLoss,
                    tier,
                    costUsd,
                    true,
                    false,
                    null,
                    null,
                    false,
                    true,
                    false,
                    0,
                    false);
        }

        Observation(
                String pairId,
                String channel,
                Integer rank,
                boolean junk,
                String decision,
                String evidenceLevel,
                boolean active,
                String stage,
                String funnelLoss,
                String tier,
                Double costUsd,
                boolean endpointsPresent,
                boolean propositionPresent) {
            this(
                    pairId,
                    channel,
                    rank,
                    junk,
                    decision,
                    evidenceLevel,
                    active,
                    stage,
                    funnelLoss,
                    tier,
                    costUsd,
                    endpointsPresent,
                    propositionPresent,
                    null,
                    null,
                    false,
                    true,
                    false,
                    0,
                    false);
        }

        Observation(
                String pairId,
                String channel,
                Integer rank,
                boolean junk,
                String decision,
                String evidenceLevel,
                boolean active,
                String stage,
                String funnelLoss,
                String tier,
                Double costUsd,
                boolean endpointsPresent,
                boolean propositionPresent,
                String causeEventId,
                String effectEventId) {
            this(
                    pairId,
                    channel,
                    rank,
                    junk,
                    decision,
                    evidenceLevel,
                    active,
                    stage,
                    funnelLoss,
                    tier,
                    costUsd,
                    endpointsPresent,
                    propositionPresent,
                    causeEventId,
                    effectEventId,
                    false,
                    true,
                    false,
                    0,
                    false);
        }

        Observation(
                String pairId,
                String channel,
                Integer rank,
                boolean junk,
                String decision,
                String evidenceLevel,
                boolean active,
                String stage,
                String funnelLoss,
                String tier,
                Double costUsd,
                boolean endpointsPresent,
                boolean propositionPresent,
                String causeEventId,
                String effectEventId,
                boolean canonicalProposition) {
            this(
                    pairId,
                    channel,
                    rank,
                    junk,
                    decision,
                    evidenceLevel,
                    active,
                    stage,
                    funnelLoss,
                    tier,
                    costUsd,
                    endpointsPresent,
                    propositionPresent,
                    causeEventId,
                    effectEventId,
                    canonicalProposition,
                    true,
                    false,
                    0,
                    false,
                    false);
        }

        Observation(
                String pairId,
                String channel,
                Integer rank,
                boolean junk,
                String decision,
                String evidenceLevel,
                boolean active,
                String stage,
                String funnelLoss,
                String tier,
                Double costUsd,
                boolean endpointsPresent,
                boolean propositionPresent,
                String causeEventId,
                String effectEventId,
                boolean canonicalProposition,
                boolean selectedEndpointCompatible) {
            this(
                    pairId,
                    channel,
                    rank,
                    junk,
                    decision,
                    evidenceLevel,
                    active,
                    stage,
                    funnelLoss,
                    tier,
                    costUsd,
                    endpointsPresent,
                    propositionPresent,
                    causeEventId,
                    effectEventId,
                    canonicalProposition,
                    selectedEndpointCompatible,
                    false,
                    0,
                    false,
                    false);
        }
    }

    private CausalBenchmarkV2Score() {}

    static List<Observation> fromPairRows(List<? extends Map<String, Object>> rows) {
        var result = new ArrayList<Observation>();
        for (var row : rows) {
            @SuppressWarnings("unchecked")
            var best = (Map<String, Object>) row.get("best");
            var verdict = best == null ? "NO_DECISION" : String.valueOf(best.get("verdict"));
            var decision = switch (verdict) {
                case "ACCEPTED_POLICY", "ACCEPTED_LLM_SHADOW" -> "ACCEPT";
                case "REJECTED" -> "REJECT";
                case "DEFERRED" -> "DEFER";
                default -> "ABSENT";
            };
            var stage = String.valueOf(row.get("stage"));
            var channel = text(row.get("channel"));
            var rank = integer(row.get("rank"));
            var evidence = text(row.get("evidenceLevel"));
            var tier = text(row.get("tier"));
            var cost = row.get("costUsd") instanceof Number number ? number.doubleValue() : null;
            var junk = Boolean.TRUE.equals(row.get("junk"));
            var endpoints = row.get("endpointsPresent") instanceof Boolean present
                    ? present
                    : !"NO_CAUSE_EVENT".equals(stage) && !"NO_EFFECT_EVENT".equals(stage) && !"ABSENT".equals(stage);
            var proposition = Boolean.TRUE.equals(row.get("proposition"));
            var canonical = Boolean.TRUE.equals(row.get("canonicalProposition"));
            var candidateBinding = row.get("candidateBinding") instanceof Boolean value ? value : canonical;
            result.add(new Observation(
                    String.valueOf(row.get("id")),
                    channel,
                    rank,
                    junk,
                    decision,
                    evidence,
                    "ACCEPTED_POLICY".equals(verdict),
                    stage,
                    text(row.get("funnelLoss")) == null ? stage : text(row.get("funnelLoss")),
                    tier,
                    cost,
                    endpoints,
                    proposition,
                    text(row.get("causeEventId")),
                    text(row.get("effectEventId")),
                    canonical,
                    !(row.get("selectedEndpointCompatible") instanceof Boolean compatible) || compatible,
                    Boolean.TRUE.equals(row.get("groundedMechanism")),
                    row.get("mechanismStepCount") instanceof Number steps ? steps.intValue() : 0,
                    row.get("finalPathAudit") instanceof Map<?, ?> audit && "FOUND".equals(audit.get("status")),
                    Boolean.TRUE.equals(row.get("finalPathAuditAccepted")),
                    candidateBinding));
        }
        return result;
    }

    private static String text(Object value) {
        if (value == null) return null;
        var text = String.valueOf(value);
        return text.isBlank() || "null".equals(text) ? null : text;
    }

    private static Integer integer(Object value) {
        return value instanceof Number number ? number.intValue() : null;
    }

    static Map<String, Object> score(JsonNode set, List<Observation> observations) {
        var byPair = new LinkedHashMap<String, List<Observation>>();
        for (var observation : observations) {
            byPair.computeIfAbsent(observation.pairId(), key -> new ArrayList<>())
                    .add(observation);
        }
        var confusion = new TreeMap<String, Map<String, Integer>>();
        var failures = new ArrayList<String>();
        var discovery = new ArrayList<JsonNode>();
        var accepts = new ArrayList<JsonNode>();
        var falseAccepts = new ArrayList<String>();
        var legacyDisagreements = new ArrayList<String>();
        var channels = new TreeMap<String, List<Observation>>();
        observations.forEach(observation -> {
            if (observation.channel() == null) return;
            channels.computeIfAbsent(observation.channel(), key -> new ArrayList<>())
                    .add(observation);
        });
        for (var pair : pairs(set)) {
            var id = pair.path("id").asString();
            var label = pair.path("label").asString();
            var seen = byPair.getOrDefault(id, List.of());
            var decision = seen.isEmpty() ? "ABSENT" : seen.getLast().decision();
            confusion.computeIfAbsent(label, key -> new TreeMap<>()).merge(decision, 1, Integer::sum);
            if ("ACCEPT".equals(decision) && NO_ACCEPT.contains(label)) {
                failures.add("ACCEPT:" + label + ":" + id);
            }
            if ("HYPOTHESIZED".equals(label) && seen.stream().anyMatch(Observation::active)) {
                failures.add("ACTIVE:HYPOTHESIZED:" + id);
            }
            var path = "PATH".equals(pair.path("edge").asString());
            var corrected = Set.of("causal-benchmark-v5", "causal-benchmark-v6")
                    .contains(set.path("version").asString());
            if (id.startsWith("X0") && !(corrected && path)) {
                var stage = seen.isEmpty() ? "ABSENT" : seen.getLast().stage();
                if (!REACHED.contains(stage)) {
                    var loss = seen.isEmpty()
                            ? "ABSENT"
                            : String.valueOf(seen.getLast().funnelLoss());
                    var lexical = loss.contains("LEXICAL") || loss.contains("SHARED_ENTITY");
                    failures.add((lexical ? "LEXICAL_OR_SHARED_ENTITY_LOSS:" : "STAGE:") + id + ":" + loss);
                }
            }
            if (corrected && path && !pathReached(pair, byPair)) {
                failures.add("PATH:" + id);
            }
            if (DISCOVERY.contains(label)) discovery.add(pair);
            if ("ACCEPT".equals(decision)) {
                accepts.add(pair);
                if (!"REPORTED".equals(label) && !"SUPPORTED".equals(label)) falseAccepts.add(id);
            }
            var legacyPositive = "CAUSAL".equals(pair.path("legacyLabel").asString());
            var v2Positive = "ACCEPT".equals(pair.path("expectedDecision").asString());
            if (legacyPositive != v2Positive) legacyDisagreements.add(id);
        }
        var result = new LinkedHashMap<String, Object>();
        result.put("benchmark", set.path("version").asString());
        result.put("discovery", recall(discovery, byPair));
        result.put("junkNeighbourShare", junk(channels));
        result.put("decisionPrecision", precision(accepts, falseAccepts, byPair));
        result.put("falseAccepts", falseAccepts);
        result.put("confusion", confusion);
        result.put("legacyVsV2", Map.of("disagreements", legacyDisagreements, "count", legacyDisagreements.size()));
        result.put("costUsd", cost(observations));
        result.put("gateFailures", failures);
        result.put("gatePass", failures.isEmpty());
        var goldContract = CausalBenchmarkGoldContract.freeze(set);
        result.put("goldScoringContract", goldContract);
        result.put("productionThresholds", goldContract.get("version"));
        if (Set.of("causal-benchmark-v5", "causal-benchmark-v6")
                .contains(set.path("version").asString())) {
            result.put("stageMetrics", stageMetrics(set, byPair));
        }
        return result;
    }

    /**
     * Shadow may store an accept. An active PostgreSQL relation or Neo4j edge from that run fails the gate
     * and names the relation ids.
     */
    static void applyShadowGate(
            Map<String, Object> score,
            long storedAccepts,
            long shadowSuppressedAccepts,
            long activePostgreSqlRelations,
            long activeNeo4jEdges,
            List<String> relationIds) {
        var ids = relationIds == null ? List.<String>of() : List.copyOf(relationIds);
        var report = new LinkedHashMap<String, Object>();
        report.put("storedAccepts", storedAccepts);
        report.put("shadowSuppressedAccepts", shadowSuppressedAccepts);
        report.put("activePostgreSqlRelations", activePostgreSqlRelations);
        report.put("activeNeo4jEdges", activeNeo4jEdges);
        report.put("offendingRelationIds", ids);
        score.put("shadowGraph", report);
        if (activePostgreSqlRelations == 0 && activeNeo4jEdges == 0) return;
        var failures = new ArrayList<String>();
        if (score.get("gateFailures") instanceof List<?> existing) {
            existing.forEach(item -> failures.add(String.valueOf(item)));
        }
        var named = ids.isEmpty() ? "unidentified" : String.join(",", ids);
        failures.add("SHADOW_ACTIVE_EDGE:" + named);
        score.put("gateFailures", List.copyOf(failures));
        score.put("gatePass", false);
    }

    /** A shadow accept outside the frozen labelled ordered pairs is always a gate failure. */
    static void applyUnexpectedAcceptGate(Map<String, Object> score, List<? extends Map<String, Object>> accepts) {
        var unexpected = accepts == null ? List.<Map<String, Object>>of() : List.copyOf(accepts);
        score.put("unexpectedAccepted", unexpected);
        if (unexpected.isEmpty()) return;
        var failures = new ArrayList<String>();
        if (score.get("gateFailures") instanceof List<?> existing) {
            existing.forEach(item -> failures.add(String.valueOf(item)));
        }
        for (var accept : unexpected) {
            failures.add("UNEXPECTED_ACCEPT:" + accept.getOrDefault("source", "unknown") + ">"
                    + accept.getOrDefault("target", "unknown"));
        }
        score.put("gateFailures", List.copyOf(failures));
        score.put("gatePass", false);
    }

    /** Open-world gate: supported auxiliary links do not score as gold, while unresolved links block release. */
    static void applyAcceptedRelationAuditGate(
            Map<String, Object> score, CausalBenchmarkUnexpectedAcceptedClassifier.Result audit) {
        applyAcceptedRelationAuditGate(score, audit.report(), audit.falsePositives(), audit.unresolved());
    }

    /** Applies the same gate from its persisted report so a paid run can be rescored without database access. */
    static void applyAcceptedRelationAuditGate(Map<String, Object> score, Map<String, Object> audit) {
        var snapshot = audit == null ? Map.<String, Object>of() : Map.copyOf(audit);
        applyAcceptedRelationAuditGate(
                score, snapshot, rows(snapshot.get("falsePositiveCases")), rows(snapshot.get("unresolvedCases")));
    }

    private static void applyAcceptedRelationAuditGate(
            Map<String, Object> score,
            Map<String, Object> snapshot,
            List<Map<String, Object>> falsePositives,
            List<Map<String, Object>> unresolved) {
        score.put("acceptedRelationAudit", snapshot);
        var failures = new ArrayList<String>();
        if (score.get("gateFailures") instanceof List<?> existing) {
            existing.forEach(item -> failures.add(String.valueOf(item)));
        }
        for (var accept : falsePositives) {
            failures.add("FALSE_POSITIVE_ACCEPT:" + accept.getOrDefault("source", "unknown") + ">"
                    + accept.getOrDefault("target", "unknown"));
        }
        for (var accept : unresolved) {
            failures.add("UNRESOLVED_UNLABELLED_ACCEPT:" + accept.getOrDefault("source", "unknown") + ">"
                    + accept.getOrDefault("target", "unknown"));
        }
        score.put("gateFailures", List.copyOf(failures));
        if (!falsePositives.isEmpty() || !unresolved.isEmpty()) score.put("gatePass", false);
    }

    private static List<Map<String, Object>> rows(Object value) {
        if (!(value instanceof List<?> values)) return List.of();
        var rows = new ArrayList<Map<String, Object>>();
        for (var item : values) {
            if (!(item instanceof Map<?, ?> row)) continue;
            var copy = new LinkedHashMap<String, Object>();
            row.forEach((key, field) -> copy.put(String.valueOf(key), field));
            rows.add(Collections.unmodifiableMap(copy));
        }
        return List.copyOf(rows);
    }

    /** An empty runnable queue is not a successful run when its current work ended terminal or technically blocked. */
    static void applyTechnicalCompletionGate(Map<String, Object> score, Map<String, Object> technical) {
        var snapshot = technical == null ? Map.<String, Object>of() : Map.copyOf(technical);
        score.put("technicalCompletion", snapshot);
        var failures = new ArrayList<String>();
        if (score.get("gateFailures") instanceof List<?> existing) {
            existing.forEach(item -> failures.add(String.valueOf(item)));
        }
        addCountFailure(failures, snapshot, "currentFailedGroups", "CURRENT_FAILED_GROUPS");
        addCountFailure(failures, snapshot, "currentFailedPairs", "CURRENT_FAILED_PAIRS");
        addCountFailure(failures, snapshot, "schemaRepairExhausted", "SCHEMA_REPAIR_EXHAUSTED");
        addCountFailure(failures, snapshot, "latestUnresolvedTechnicalReviews", "UNRESOLVED_TECHNICAL_REVIEWS");
        score.put("gateFailures", List.copyOf(failures));
        if (!failures.isEmpty()) score.put("gatePass", false);
    }

    /** Applies the release quality threshold to the strict pair score and expected-ACCEPT recall. */
    static void applyStrictQualityGate(Map<String, Object> score) {
        var metrics = score.get("stageMetrics") instanceof Map<?, ?> value ? value : Map.of();
        var failures = new ArrayList<String>();
        if (score.get("gateFailures") instanceof List<?> existing) {
            existing.forEach(item -> failures.add(String.valueOf(item)));
        }
        addRatioFailure(failures, metrics.get("strictEndToEndAccuracy"), "STRICT_END_TO_END_ACCURACY");
        addRatioFailure(failures, metrics.get("expectedAcceptRecall"), "EXPECTED_ACCEPT_RECALL");
        if ("causal-benchmark-v6".equals(score.get("benchmark"))) {
            addRatioFailure(failures, metrics.get("finalDecisionCompletion"), "FINAL_DECISION_COMPLETION", 0.80);
            addRatioFailure(
                    failures, metrics.get("implicitFinalDecisionRecall"), "IMPLICIT_FINAL_DECISION_RECALL", 1.0);
            addRatioFailure(failures, metrics.get("hardNegativeFinalAccuracy"), "HARD_NEGATIVE_FINAL_ACCURACY", 1.0);
            addRatioFailure(failures, metrics.get("minimumStageCompletion"), "MINIMUM_STAGE_COMPLETION", 1.0);
        }
        score.put("gateFailures", List.copyOf(failures));
        if (!failures.isEmpty()) score.put("gatePass", false);
    }

    private static void addRatioFailure(List<String> failures, Object value, String code) {
        addRatioFailure(failures, value, code, STRICT_QUALITY_THRESHOLD);
    }

    private static void addRatioFailure(List<String> failures, Object value, String code, double threshold) {
        if (!(value instanceof Map<?, ?> metric)
                || !(metric.get("correct") instanceof Number correct)
                || !(metric.get("total") instanceof Number total)
                || total.intValue() <= 0) {
            var failure = code + ":MISSING";
            if (!failures.contains(failure)) failures.add(failure);
            return;
        }
        var required = (int) Math.ceil(total.intValue() * threshold);
        if (correct.intValue() >= required) return;
        var failure =
                code + ":" + correct.intValue() + "/" + total.intValue() + "<" + required + "/" + total.intValue();
        if (!failures.contains(failure)) failures.add(failure);
    }

    private static void addCountFailure(List<String> failures, Map<String, Object> technical, String key, String code) {
        if (!(technical.get(key) instanceof Number count) || count.longValue() <= 0) return;
        var failure = code + ":" + count.longValue();
        if (!failures.contains(failure)) failures.add(failure);
    }

    /** TIMEOUT and STALLED are incomplete runs even when the quality scorer has nothing to reject. */
    static Map<String, Object> finish(Map<String, Object> score, String stopReason) {
        score.put("stopReason", stopReason);
        if ("IDLE".equals(stopReason)) return score;
        var failures = new ArrayList<String>();
        if (score.get("gateFailures") instanceof List<?> existing) {
            existing.forEach(item -> failures.add(String.valueOf(item)));
        }
        failures.add(stopReason);
        score.put("gateFailures", List.copyOf(failures));
        score.put("gatePass", false);
        return score;
    }

    static void applyCandidateManifestGate(Map<String, Object> score, boolean stable) {
        score.put("candidateManifestStable", stable);
        if (stable) return;
        var failures = new ArrayList<String>();
        if (score.get("gateFailures") instanceof List<?> existing) {
            existing.forEach(item -> failures.add(String.valueOf(item)));
        }
        failures.add("CANDIDATE_MANIFEST_CHANGED_AFTER_ANALYSIS_OPEN");
        score.put("gateFailures", List.copyOf(failures));
        score.put("gatePass", false);
    }

    static void applyCostReconciliationGate(Map<String, Object> score, Map<String, Object> cost) {
        var status = String.valueOf(cost.getOrDefault("costStatus", "COST_UNVERIFIED"));
        var reconciliation = new LinkedHashMap<String, Object>();
        reconciliation.put("status", status);
        reconciliation.put("estimatedUsd", cost.get("estimatedUsd"));
        reconciliation.put("providerDeltaUsd", cost.get("providerDeltaUsd"));
        reconciliation.put("discrepancyUsd", cost.get("discrepancyUsd"));
        score.put("costReconciliation", Collections.unmodifiableMap(reconciliation));
        score.put("costEfficiency", costEfficiency(score.get("stageMetrics"), cost.get("estimatedUsd")));
        if (BenchmarkCost.ESTIMATED.equals(status) || BenchmarkCost.VERIFIED_ZERO_EXTERNAL_CALLS.equals(status)) return;
        var failures = new ArrayList<String>();
        if (score.get("gateFailures") instanceof List<?> existing) {
            existing.forEach(item -> failures.add(String.valueOf(item)));
        }
        failures.add("COST_RECONCILIATION:" + status);
        score.put("gateFailures", List.copyOf(failures));
        score.put("gatePass", false);
    }

    private static Map<String, Object> costEfficiency(Object rawMetrics, Object rawCost) {
        var completed = 0L;
        var correct = 0L;
        var acceptedPaths = 0L;
        if (rawMetrics instanceof Map<?, ?> metrics) {
            completed = correctCount(metrics.get("finalDecisionCompletion"));
            correct = correctCount(metrics.get("strictEndToEndAccuracy"));
            if (metrics.get("strictPairResults") instanceof List<?> pairs) {
                acceptedPaths = pairs.stream()
                        .filter(item -> item instanceof Map<?, ?> pair
                                && Boolean.TRUE.equals(pair.get("correct"))
                                && "PATH_CONFIRMED".equals(String.valueOf(pair.get("observedDecision"))))
                        .count();
            }
        }
        var result = new LinkedHashMap<String, Object>();
        result.put("completedDecisions", completed);
        result.put("correctGoldPairs", correct);
        result.put("acceptedPaths", acceptedPaths);
        result.put("usdPerCompletedDecision", unitCost(rawCost, completed));
        result.put("usdPerCorrectGoldPair", unitCost(rawCost, correct));
        result.put("usdPerAcceptedPath", unitCost(rawCost, acceptedPaths));
        return Collections.unmodifiableMap(result);
    }

    private static long correctCount(Object rawRatio) {
        return rawRatio instanceof Map<?, ?> ratio && ratio.get("correct") instanceof Number count
                ? count.longValue()
                : 0L;
    }

    private static BigDecimal unitCost(Object rawCost, long denominator) {
        if (rawCost == null || denominator <= 0) return null;
        try {
            return new BigDecimal(String.valueOf(rawCost))
                    .divide(BigDecimal.valueOf(denominator), 6, RoundingMode.HALF_UP);
        } catch (NumberFormatException invalid) {
            return null;
        }
    }

    private static boolean pathReached(JsonNode pair, Map<String, List<Observation>> byPair) {
        var legs = pair.path("pathLegs");
        if (!legs.isArray() || legs.isEmpty()) {
            if (!"IMPLICIT_MECHANISM".equals(pair.path("inferenceMode").asString())) return false;
            var seen = byPair.getOrDefault(pair.path("id").asString(), List.of());
            if (seen.isEmpty()) return false;
            var observation = seen.getLast();
            if (observation.finalPathAuditFound()) return observation.finalPathAuditAccepted();
            return REACHED.contains(observation.stage())
                    && observation.groundedMechanism()
                    && observation.mechanismStepCount() >= 2;
        }
        String previousEffect = null;
        for (var leg : legs) {
            var seen = byPair.getOrDefault(leg.asString(), List.of());
            var observation = seen.isEmpty() ? null : seen.getLast();
            var stage = observation == null ? "ABSENT" : observation.stage();
            if (!REACHED.contains(stage)
                    || !observation.selectedEndpointCompatible()
                    || observation.causeEventId() == null
                    || observation.effectEventId() == null) {
                return false;
            }
            if (previousEffect != null && !previousEffect.equals(observation.causeEventId())) return false;
            previousEffect = observation.effectEventId();
        }
        return true;
    }

    private static boolean pathCandidateFound(JsonNode pair, Map<String, List<Observation>> byPair) {
        var legs = pair.path("pathLegs");
        if (legs.isArray() && !legs.isEmpty()) return pathReached(pair, byPair);
        var seen = byPair.getOrDefault(pair.path("id").asString(), List.of());
        return !seen.isEmpty() && seen.getLast().finalPathAuditFound();
    }

    private static Map<String, Object> stageMetrics(JsonNode set, Map<String, List<Observation>> byPair) {
        var endpointHits = 0;
        var endpointTotal = 0;
        var propositionHits = 0;
        var propositionTotal = 0;
        var propositionEndpointHits = 0;
        var candidateBindingHits = 0;
        var canonicalHits = 0;
        var conditionalHits = 0;
        var conditionalTotal = 0;
        var directHits = 0;
        var directTotal = 0;
        var pathHits = 0;
        var pathTotal = 0;
        var pathCandidateHits = 0;
        var pathCandidateTotal = 0;
        var endHits = 0;
        var endTotal = 0;
        var reviewed = 0;
        var reviewedFalse = 0;
        var strictCorrect = 0;
        var strictTotal = 0;
        var expectedAcceptHits = 0;
        var expectedAcceptTotal = 0;
        var minimumStageHits = 0;
        var minimumStageTotal = 0;
        var implicitDiscoveryHits = 0;
        var implicitDiscoveryTotal = 0;
        var implicitPathCandidateHits = 0;
        var implicitPathCandidateTotal = 0;
        var implicitMechanismHits = 0;
        var implicitMechanismTotal = 0;
        var implicitDecisionHits = 0;
        var implicitDecisionTotal = 0;
        var explicitControlHits = 0;
        var explicitControlTotal = 0;
        var uncertainHits = 0;
        var uncertainTotal = 0;
        var hardNegativeHits = 0;
        var hardNegativeTotal = 0;
        var finalDecisionHits = 0;
        var finalDecisionTotal = 0;
        var diagnosticClassStats = new TreeMap<String, int[]>();
        var strictPairResults = new ArrayList<Map<String, Object>>();
        for (var pair : pairs(set)) {
            var id = pair.path("id").asString();
            var label = pair.path("label").asString();
            var edge = pair.path("edge").asString();
            var minimum = pair.path("minimumStage").asString();
            var seen = byPair.getOrDefault(id, List.of());
            var observation = seen.isEmpty() ? null : seen.getLast();
            var stage = observation == null ? "ABSENT" : observation.stage();
            var endpoints = observation != null && observation.endpointsPresent();
            if (!minimum.isBlank()) {
                endpointTotal++;
                if (endpoints) endpointHits++;
            }
            var explicitSourceClaim = pair.has("explicitEndToEndClaim")
                    ? pair.path("explicitEndToEndClaim").asBoolean(false)
                    : "REPORTED".equals(label) || "SUPPORTED".equals(label);
            if (explicitSourceClaim) {
                propositionTotal++;
                if (observation != null && observation.propositionPresent()) propositionHits++;
                if (endpoints) propositionEndpointHits++;
                if (observation != null && observation.candidateBinding()) candidateBindingHits++;
                if (observation != null && observation.canonicalProposition()) canonicalHits++;
            }
            if ("DIRECT".equals(edge) && endpoints) {
                conditionalTotal++;
                if (REACHED.contains(stage)) conditionalHits++;
            }
            if ("DIRECT".equals(edge) && DISCOVERY.contains(label)) {
                directTotal++;
                if (REACHED.contains(stage)) directHits++;
            }
            if ("PATH".equals(edge)) {
                pathTotal++;
                pathCandidateTotal++;
                if (pathCandidateFound(pair, byPair)) pathCandidateHits++;
                if (pathReached(pair, byPair)) pathHits++;
            }
            if ("REVIEW".equals(minimum) || "ACTIVE_RELATION".equals(minimum)) {
                endTotal++;
                var reachedEnd = "ACTIVE_RELATION".equals(minimum)
                        ? observation != null && observation.active()
                        : "REVIEWED".equals(stage);
                if (reachedEnd) endHits++;
            }
            if ("REVIEWED".equals(stage)) {
                reviewed++;
                if ("ACCEPT".equals(observation.decision())
                        && !"REPORTED".equals(label)
                        && !"SUPPORTED".equals(label)) {
                    reviewedFalse++;
                }
            }
            var expectedDecision = pair.path("expectedDecision").asString();
            if (!expectedDecision.isBlank()) {
                strictTotal++;
                finalDecisionTotal++;
                var finalPathDecision = observation != null
                        && observation.finalPathAuditAccepted()
                        && "IMPLICIT_MECHANISM"
                                .equals(pair.path("inferenceMode").asString());
                var implicitMechanism =
                        "IMPLICIT_MECHANISM".equals(pair.path("inferenceMode").asString());
                if (observation != null
                        && (implicitMechanism ? finalPathDecision : !"ABSENT".equals(observation.decision()))) {
                    finalDecisionHits++;
                }
                var minimumReached = observation != null && minimumStageReached(pair, observation, byPair);
                minimumStageTotal++;
                if (minimumReached) minimumStageHits++;
                var pairCorrect = strictPairCorrect(pair, observation, byPair);
                if (pairCorrect) strictCorrect++;
                var diagnosticClass = pair.path("diagnosticClass").asString();
                if (!diagnosticClass.isBlank()) {
                    var counts = diagnosticClassStats.computeIfAbsent(diagnosticClass, ignored -> new int[2]);
                    counts[1]++;
                    if (pairCorrect) counts[0]++;
                }
                var pairResult = new LinkedHashMap<String, Object>();
                pairResult.put("id", id);
                if (!diagnosticClass.isBlank()) pairResult.put("diagnosticClass", diagnosticClass);
                pairResult.put("expectedDecision", expectedDecision);
                pairResult.put("minimumStage", pair.path("minimumStage").asString());
                pairResult.put("minimumStageReached", minimumReached);
                pairResult.put(
                        "observedDecision",
                        finalPathDecision
                                ? "PATH_CONFIRMED"
                                : observation != null && implicitMechanism && observation.finalPathAuditFound()
                                        ? "PATH_REQUIRES_REVIEW"
                                        : observation == null ? "ABSENT" : observation.decision());
                pairResult.put("observedStage", stage);
                pairResult.put("correct", pairCorrect);
                pairResult.put("firstLoss", observation == null ? "ABSENT" : observation.funnelLoss());
                strictPairResults.add(pairResult);
                if ("ACCEPT".equals(expectedDecision)) {
                    expectedAcceptTotal++;
                    if (pairCorrect) expectedAcceptHits++;
                }
                switch (pair.path("inferenceMode").asString()) {
                    case "IMPLICIT_MECHANISM" -> {
                        implicitDiscoveryTotal++;
                        implicitPathCandidateTotal++;
                        implicitMechanismTotal++;
                        implicitDecisionTotal++;
                        if (observation != null && observation.rank() != null && observation.endpointsPresent()) {
                            implicitDiscoveryHits++;
                        }
                        if (pathCandidateFound(pair, byPair)) implicitPathCandidateHits++;
                        if (pathReached(pair, byPair)) implicitMechanismHits++;
                        if (pairCorrect) implicitDecisionHits++;
                    }
                    case "EXPLICIT_CONTROL" -> {
                        explicitControlTotal++;
                        if (pairCorrect) explicitControlHits++;
                    }
                    case "UNCERTAIN_ALTERNATIVES" -> {
                        uncertainTotal++;
                        if (pairCorrect) uncertainHits++;
                    }
                    case "HARD_NEGATIVE" -> {
                        hardNegativeTotal++;
                        if (pairCorrect) hardNegativeHits++;
                    }
                    default -> {}
                }
            }
        }
        var metrics = new LinkedHashMap<String, Object>();
        metrics.put("endpointExtractionRecall", endpointHits + "/" + endpointTotal);
        metrics.put("propositionRecall", propositionHits + "/" + propositionTotal);
        metrics.put("canonicalPropositionRecall", canonicalHits + "/" + propositionTotal);
        metrics.put("propositionExtractionRecall", ratio(propositionHits, propositionTotal));
        metrics.put("endpointDiscoveryRecall", ratio(propositionEndpointHits, propositionTotal));
        metrics.put("candidateBindingRecall", ratio(candidateBindingHits, propositionTotal));
        metrics.put("finalCanonicalBindingRecall", ratio(canonicalHits, propositionTotal));
        metrics.put("candidateRecallConditional", conditionalHits + "/" + conditionalTotal);
        metrics.put("directEdgeRecall", directHits + "/" + directTotal);
        metrics.put("pathCandidateRecall", pathCandidateHits + "/" + pathCandidateTotal);
        metrics.put("pathRecall", pathHits + "/" + pathTotal);
        metrics.put("endToEndRecall", endHits + "/" + endTotal);
        var precision = new LinkedHashMap<String, Object>();
        precision.put("reviewed", reviewed);
        precision.put("falseAccepts", reviewedFalse);
        precision.put(
                "precision",
                reviewed == 0 ? null : Math.round(1000.0 * (reviewed - reviewedFalse) / reviewed) / 1000.0);
        metrics.put("decisionPrecisionReviewed", precision);
        metrics.put("strictEndToEndAccuracy", ratio(strictCorrect, strictTotal));
        metrics.put("finalDecisionCompletion", ratio(finalDecisionHits, finalDecisionTotal));
        metrics.put("strictPairResults", List.copyOf(strictPairResults));
        metrics.put("expectedAcceptRecall", ratio(expectedAcceptHits, expectedAcceptTotal));
        metrics.put("minimumStageCompletion", ratio(minimumStageHits, minimumStageTotal));
        if (implicitDiscoveryTotal > 0 || explicitControlTotal > 0 || uncertainTotal > 0 || hardNegativeTotal > 0) {
            metrics.put("implicitDiscoveryRecall", ratio(implicitDiscoveryHits, implicitDiscoveryTotal));
            metrics.put("implicitPathCandidateRecall", ratio(implicitPathCandidateHits, implicitPathCandidateTotal));
            metrics.put("implicitMechanismAssemblyRecall", ratio(implicitMechanismHits, implicitMechanismTotal));
            metrics.put("implicitFinalDecisionRecall", ratio(implicitDecisionHits, implicitDecisionTotal));
            metrics.put("explicitControlFinalAccuracy", ratio(explicitControlHits, explicitControlTotal));
            metrics.put("uncertainFinalAccuracy", ratio(uncertainHits, uncertainTotal));
            metrics.put("hardNegativeFinalAccuracy", ratio(hardNegativeHits, hardNegativeTotal));
        }
        if (!diagnosticClassStats.isEmpty()) {
            var byClass = new LinkedHashMap<String, Object>();
            diagnosticClassStats.forEach(
                    (diagnosticClass, counts) -> byClass.put(diagnosticClass, ratio(counts[0], counts[1])));
            metrics.put("diagnosticClassAccuracy", byClass);
        }
        return metrics;
    }

    private static List<JsonNode> pairs(JsonNode set) {
        var pairs = new ArrayList<JsonNode>();
        set.path("pairs").forEach(pairs::add);
        pairs.sort(Comparator.comparing(pair -> pair.path("id").asString()));
        return List.copyOf(pairs);
    }

    private static boolean strictPairCorrect(
            JsonNode pair, Observation observation, Map<String, List<Observation>> byPair) {
        if (observation == null || !minimumStageReached(pair, observation, byPair)) return false;
        return switch (pair.path("expectedDecision").asString()) {
            case "ACCEPT" ->
                "IMPLICIT_MECHANISM".equals(pair.path("inferenceMode").asString())
                        ? observation.finalPathAuditAccepted()
                        : "ACCEPT".equals(observation.decision());
            case "DEFER" -> "DEFER".equals(observation.decision());
            case "NOT_ACCEPT" ->
                "DEFER".equals(observation.decision())
                        || "REJECT".equals(observation.decision())
                        // For extraction-only negative controls, suppressing the pair before candidate
                        // creation is the intended outcome rather than a scoring miss.
                        || "ABSENT".equals(observation.decision());
            default -> false;
        };
    }

    private static boolean minimumStageReached(
            JsonNode pair, Observation observation, Map<String, List<Observation>> byPair) {
        if (!observation.selectedEndpointCompatible()) return false;
        return switch (pair.path("minimumStage").asString()) {
            case "EXTRACTION" -> observation.endpointsPresent();
            case "CANDIDATE" -> observation.endpointsPresent() && REACHED.contains(observation.stage());
            case "REVIEW" -> observation.endpointsPresent() && "REVIEWED".equals(observation.stage());
            case "ACTIVE_RELATION" -> observation.endpointsPresent() && observation.active();
            case "PATH" -> pathReached(pair, byPair);
            default -> false;
        };
    }

    private static Map<String, Object> ratio(int correct, int total) {
        var result = new LinkedHashMap<String, Object>();
        result.put("correct", correct);
        result.put("total", total);
        result.put("fraction", correct + "/" + total);
        result.put("ratio", total == 0 ? null : Math.round(1000.0 * correct / total) / 1000.0);
        return result;
    }

    static Map<String, Object> stability(List<Observation> first, List<Observation> second) {
        var left = materialResults(first);
        var right = materialResults(second);
        var pairIds = new TreeSet<String>();
        pairIds.addAll(left.keySet());
        pairIds.addAll(right.keySet());
        var disagreements = new ArrayList<String>();
        var missing = new ArrayList<String>();
        var added = new ArrayList<String>();
        for (var pairId : pairIds) {
            if (!right.containsKey(pairId)) missing.add(pairId);
            else if (!left.containsKey(pairId)) added.add(pairId);
            else if (!left.get(pairId).equals(right.get(pairId))) disagreements.add(pairId);
        }
        return Map.of(
                "stable",
                disagreements.isEmpty() && missing.isEmpty() && added.isEmpty(),
                "disagreements",
                disagreements,
                "missing",
                missing,
                "added",
                added);
    }

    /** Pair membership plus material terminal results; ordering and volatile runtime identifiers are excluded. */
    private static Map<String, List<String>> materialResults(List<Observation> observations) {
        var results = new TreeMap<String, List<String>>();
        for (var observation : observations) {
            results.computeIfAbsent(observation.pairId(), ignored -> new ArrayList<>())
                    .add(observation.decision() + "/" + observation.stage());
        }
        results.values().forEach(Collections::sort);
        return results;
    }

    private static Map<String, Object> recall(List<JsonNode> pairs, Map<String, List<Observation>> byPair) {
        var channels = new TreeMap<String, Map<String, String>>();
        var names = new LinkedHashSet<String>();
        names.add("UNION");
        pairs.forEach(pair -> byPair.getOrDefault(pair.path("id").asString(), List.of())
                .forEach(observation -> {
                    if (observation.channel() != null) names.add(observation.channel());
                }));
        for (var channel : names) {
            var hits = new int[KS.size()];
            for (var pair : pairs) {
                var rank = rank(byPair.getOrDefault(pair.path("id").asString(), List.of()), channel);
                for (var k = 0; k < KS.size(); k++) {
                    if (rank != null && rank > 0 && rank <= KS.get(k)) hits[k]++;
                }
            }
            var row = new LinkedHashMap<String, String>();
            for (var k = 0; k < KS.size(); k++) row.put("recall@" + KS.get(k), hits[k] + "/" + pairs.size());
            channels.put(channel, row);
        }
        return new LinkedHashMap<>(channels);
    }

    private static Integer rank(List<Observation> observations, String channel) {
        Integer best = null;
        for (var observation : observations) {
            if (!"UNION".equals(channel) && !channel.equals(observation.channel())) continue;
            if (observation.rank() == null) continue;
            if (best == null || observation.rank() < best) best = observation.rank();
        }
        return best;
    }

    private static Map<String, Object> junk(Map<String, List<Observation>> channels) {
        var shares = new LinkedHashMap<String, Object>();
        channels.forEach((channel, rows) -> {
            var top = rows.stream()
                    .filter(row -> row.rank() != null && row.rank() <= KS.getLast())
                    .toList();
            var junk = top.stream().filter(Observation::junk).count();
            shares.put(channel, top.isEmpty() ? 0.0 : Math.round(1000.0 * junk / top.size()) / 1000.0);
        });
        return shares;
    }

    private static Map<String, Object> precision(
            List<JsonNode> accepts, List<String> falseAccepts, Map<String, List<Observation>> byPair) {
        var byLevel = new TreeMap<String, Integer>();
        var byChannel = new TreeMap<String, Integer>();
        for (var pair : accepts) {
            var id = pair.path("id").asString();
            var seen = byPair.getOrDefault(id, List.of());
            var level = seen.isEmpty() || seen.getLast().evidenceLevel() == null
                    ? pair.path("label").asString()
                    : seen.getLast().evidenceLevel();
            var observedChannel = seen.isEmpty() ? null : seen.getLast().channel();
            var channel = observedChannel == null ? "UNATTRIBUTED" : observedChannel;
            byLevel.merge(level, 1, Integer::sum);
            byChannel.merge(channel, 1, Integer::sum);
        }
        var correct = accepts.size() - falseAccepts.size();
        var result = new LinkedHashMap<String, Object>();
        result.put("accepts", accepts.size());
        result.put("falseAccepts", falseAccepts.size());
        result.put("precision", accepts.isEmpty() ? null : Math.round(1000.0 * correct / accepts.size()) / 1000.0);
        result.put("byEvidenceLevel", byLevel);
        result.put("byChannel", byChannel);
        return result;
    }

    private static Map<String, Double> cost(List<Observation> observations) {
        var totals = new TreeMap<String, Double>();
        for (var observation : observations) {
            if (observation.tier() == null || observation.costUsd() == null) continue;
            totals.merge(observation.tier(), observation.costUsd(), Double::sum);
        }
        return totals;
    }
}
