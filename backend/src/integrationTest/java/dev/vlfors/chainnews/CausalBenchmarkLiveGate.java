package dev.vlfors.chainnews;

import dev.vlfors.chainnews.events.causalcontext.RelationClaimEvidence;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/** Fail-closed evidence gates checked before a paid live benchmark opens analysis. */
final class CausalBenchmarkLiveGate {
    private CausalBenchmarkLiveGate() {}

    static Map<String, Object> requireOffline(Path resultPath, ObjectMapper json) throws IOException {
        var result = read(resultPath, json, "offline result");
        if (!CausalBenchmarkFixtures.VERSION.equals(result.path("benchmark").asString())) {
            throw new IllegalStateException("offline gate requires a causal-benchmark-v6 result");
        }
        return requireImplicitV6Offline(resultPath, result);
    }

    static Map<String, Object> requireRel143Offline(Path resultPath, String sourceDatasetSha256, ObjectMapper json)
            throws IOException {
        var evidence = new LinkedHashMap<>(requireOffline(resultPath, json));
        var result = read(resultPath, json, "REL-143 offline result");
        var freeze = result.path("rel143Freeze");
        var pass = freeze.path("pass").asBoolean(false)
                && sourceDatasetSha256.equals(
                        freeze.path("canonicalDatasetSha256").asString())
                && result.path("frozenTopicReport").path("gatePass").asBoolean(false)
                && result.path("metamorphicTopicReport").path("gatePass").asBoolean(false);
        if (!pass) {
            throw new IllegalStateException("REL-143 paid run requires a passing scripted result for the exact "
                    + "frozen dataset and all three topic-family gates");
        }
        evidence.put("canonicalDatasetSha256", sourceDatasetSha256);
        evidence.put(
                "topicReportVersion",
                result.path("frozenTopicReport").path("version").asString());
        evidence.put("rel143Pass", true);
        return Map.copyOf(evidence);
    }

    private static Map<String, Object> requireImplicitV6Offline(Path resultPath, JsonNode result) {
        var frozen = result.path("frozenScore");
        var metamorphic = result.path("metamorphicScore");
        var stages = frozen.path("stageMetrics");
        var metamorphicStages = metamorphic.path("stageMetrics");
        var cost = result.path("cost");
        var pass = "IDLE".equals(result.path("frozenStopReason").asString())
                && "IDLE".equals(result.path("metamorphicStopReason").asString())
                && frozen.path("gatePass").asBoolean(false)
                && metamorphic.path("gatePass").asBoolean(false)
                && result.path("materialStability").path("stable").asBoolean(false)
                && hasEffectiveRuntimeManifest(result)
                && metricAtLeast(stages, "strictEndToEndAccuracy", 8, 10)
                && metricAtLeast(stages, "finalDecisionCompletion", 8, 10)
                && metricAtLeast(stages, "implicitDiscoveryRecall", 4, 4)
                && metricAtLeast(stages, "implicitMechanismAssemblyRecall", 4, 4)
                && metricAtLeast(stages, "implicitFinalDecisionRecall", 4, 4)
                && metricAtLeast(stages, "hardNegativeFinalAccuracy", 2, 2)
                && metricAtLeast(stages, "minimumStageCompletion", 10, 10)
                && metricAtLeast(metamorphicStages, "strictEndToEndAccuracy", 8, 10)
                && metricAtLeast(metamorphicStages, "finalDecisionCompletion", 8, 10)
                && metricAtLeast(metamorphicStages, "implicitDiscoveryRecall", 4, 4)
                && metricAtLeast(metamorphicStages, "implicitMechanismAssemblyRecall", 4, 4)
                && metricAtLeast(metamorphicStages, "implicitFinalDecisionRecall", 4, 4)
                && metricAtLeast(metamorphicStages, "hardNegativeFinalAccuracy", 2, 2)
                && metricAtLeast(metamorphicStages, "minimumStageCompletion", 10, 10)
                && result.path("activeRelations").asLong(-1) == 0
                && result.path("graph").path("causalEdges").asLong(-1) == 0
                && "VERIFIED_ZERO_EXTERNAL_CALLS".equals(cost.path("costStatus").asString())
                && cost.path("estimatedUsd").decimalValue().signum() == 0
                && cost.path("externalProviderAttemptEvents").asLong(-1) == 0;
        if (!pass) {
            throw new IllegalStateException("offline v6 gate requires an effective runtime manifest, both IDLE/pass "
                    + "runs, >=8/10 final decisions, implicit discovery/mechanism/decisions 4/4, negatives 2/2, "
                    + "stages 10/10 and zero external cost");
        }
        return Map.of(
                "path",
                resultPath.toAbsolutePath().normalize().toString(),
                "manifestFingerprint",
                runtimeFingerprint(result),
                "strictEndToEndAccuracy",
                metric(stages, "strictEndToEndAccuracy"),
                "finalDecisionCompletion",
                metric(stages, "finalDecisionCompletion"),
                "implicitFinalDecisionRecall",
                metric(stages, "implicitFinalDecisionRecall"),
                "pass",
                true);
    }

    private static boolean metricAtLeast(JsonNode stages, String name, int minimumCorrect, int requiredTotal) {
        var value = stages.path(name);
        return value.path("correct").asInt(-1) >= minimumCorrect
                && value.path("total").asInt(-1) == requiredTotal;
    }

    private static String metric(JsonNode stages, String name) {
        var value = stages.path(name);
        return value.path("correct").asInt() + "/" + value.path("total").asInt();
    }

    static Map<String, Object> requireDiagnostic(Path resultPath, String sourceDatasetSha256, ObjectMapper json)
            throws IOException {
        var result = read(resultPath, json, "diagnostic result");
        var stable = result.path("candidateManifest").path("stable").asBoolean(false);
        var pass = CausalBenchmarkFixtures.VERSION.equals(result.path("benchmark").asString())
                && "DIAGNOSTIC".equals(result.path("benchmarkScope").asString())
                && "IDLE".equals(result.path("stopReason").asString())
                && result.path("v2Score").path("gatePass").asBoolean(false)
                && stable
                && hasEffectiveRuntimeManifest(result)
                && lunaOnly(result.path("models"))
                && sourceDatasetSha256.equals(result.path("sourceDatasetSha256").asString());
        if (!pass) {
            throw new IllegalStateException("full live corpus requires a passing stable diagnostic result with an "
                    + "effective runtime manifest for the same frozen source dataset");
        }
        return Map.of(
                "path",
                resultPath.toAbsolutePath().normalize().toString(),
                "manifestFingerprint",
                runtimeFingerprint(result),
                "pass",
                true);
    }

    static void requireLunaOnly(Map<String, String> models, boolean terraRoutingEnabled) {
        var distinct = models.values().stream()
                .filter(value -> value != null && !value.isBlank())
                .distinct()
                .toList();
        if (terraRoutingEnabled
                || distinct.size() != 1
                || models.size() != 4
                || !distinct.getFirst().toLowerCase(Locale.ROOT).contains("luna")) {
            throw new IllegalStateException("live benchmark requires extraction, Luna, Terra and Sol to use "
                    + "one Luna model with Terra provider routing disabled");
        }
    }

    /** Must stay equivalent to the production exact-claim dispatch rule. */
    static boolean exactRelationDispatchClaim(RelationClaimEvidence claim, UUID source, UUID target) {
        return claim.canonical()
                && ("BOUND".equals(claim.bindingState()) || "LEGACY_BOUND".equals(claim.bindingState()))
                && source.equals(claim.causeEventId())
                && target.equals(claim.effectEventId());
    }

    private static boolean lunaOnly(JsonNode models) {
        if (!models.isObject() || models.size() != 4) return false;
        var values = new HashSet<String>();
        models.properties().forEach(entry -> values.add(entry.getValue().asString()));
        return values.size() == 1
                && values.iterator().next().toLowerCase(Locale.ROOT).contains("luna");
    }

    private static JsonNode read(Path path, ObjectMapper json, String label) throws IOException {
        if (path == null || !Files.isRegularFile(path)) {
            throw new IllegalStateException(label + " is required before paid live execution");
        }
        return json.readTree(Files.readString(path));
    }

    private static boolean hasEffectiveRuntimeManifest(JsonNode result) {
        var run = result.path("runManifest");
        var manifest = run.path("effectiveRuntimeManifest");
        var fingerprint = run.path("runtimeFingerprint").asString();
        return !fingerprint.isBlank()
                && fingerprint.equals(manifest.path("fingerprint").asString())
                && manifest.path("effective").isObject();
    }

    private static String runtimeFingerprint(JsonNode result) {
        return result.path("runManifest").path("runtimeFingerprint").asString();
    }
}
