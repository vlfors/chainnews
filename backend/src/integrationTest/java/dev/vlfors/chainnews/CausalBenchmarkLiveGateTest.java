package dev.vlfors.chainnews;

import dev.vlfors.chainnews.events.causalcontext.RelationClaimEvidence;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CausalBenchmarkLiveGateTest {
    @TempDir
    Path temp;

    private final JsonMapper json = JsonMapper.builder().build();

    @Test
    void legacyOfflineGateCannotAuthorizeCurrentRuns() throws Exception {
        var result = temp.resolve("offline.json");
        Files.writeString(result, """
                {"stopReason":"IDLE","offlineQualityGate":{"pass":true},
                 "runManifest":{"runtimeFingerprint":"offline-1","effectiveRuntimeManifest":{
                   "fingerprint":"offline-1","effective":{}}},
                 "v2Score":{"gatePass":true,"stageMetrics":{
                   "propositionRecall":"7/8","canonicalPropositionRecall":"6/8"}}}
                """);

        assertThatThrownBy(() -> CausalBenchmarkLiveGate.requireOffline(result, json))
                .hasMessageContaining("causal-benchmark-v6");
    }

    @Test
    void offlineResultWithoutEffectiveRuntimeManifestCannotOpenAReleaseGate() throws Exception {
        var result = temp.resolve("offline.json");
        var document = (ObjectNode) json.readTree(implicitV6OfflineResult(10, 4));
        document.remove("runManifest");
        Files.writeString(result, json.writeValueAsString(document));

        assertThatThrownBy(() -> CausalBenchmarkLiveGate.requireOffline(result, json))
                .hasMessageContaining("effective runtime manifest");
    }

    @Test
    void implicitV6OfflineGateRequiresFinalDecisionsAndEveryImplicitMechanism() throws Exception {
        var result = temp.resolve("offline-v6.json");
        Files.writeString(result, implicitV6OfflineResult(9, 4));

        assertThat(CausalBenchmarkLiveGate.requireOffline(result, json))
                .containsEntry("pass", true)
                .containsEntry("finalDecisionCompletion", "9/10")
                .containsEntry("implicitFinalDecisionRecall", "4/4");

        Files.writeString(result, implicitV6OfflineResult(7, 4));
        assertThatThrownBy(() -> CausalBenchmarkLiveGate.requireOffline(result, json))
                .hasMessageContaining(">=8/10 final decisions");

        Files.writeString(result, implicitV6OfflineResult(9, 3));
        assertThatThrownBy(() -> CausalBenchmarkLiveGate.requireOffline(result, json))
                .hasMessageContaining("implicit discovery/mechanism/decisions 4/4");
    }

    @Test
    void rel143OfflineGateMustMatchTheExactFrozenDatasetAndAllTopicReports() throws Exception {
        var result = temp.resolve("offline-rel143.json");
        var document = (ObjectNode) json.readTree(implicitV6OfflineResult(10, 4));
        document.putObject("rel143Freeze").put("pass", true).put("canonicalDatasetSha256", "dataset-rel143");
        document.putObject("frozenTopicReport")
                .put("version", "rel-143-topic-report-v1")
                .put("gatePass", true);
        document.putObject("metamorphicTopicReport").put("gatePass", true);
        Files.writeString(result, document.toString());

        assertThat(CausalBenchmarkLiveGate.requireRel143Offline(result, "dataset-rel143", json))
                .containsEntry("rel143Pass", true)
                .containsEntry("canonicalDatasetSha256", "dataset-rel143");
        assertThatThrownBy(() -> CausalBenchmarkLiveGate.requireRel143Offline(result, "changed", json))
                .hasMessageContaining("exact frozen dataset");
    }

    @Test
    void fullCorpusRequiresStableDiagnosticFromTheSameDataset() throws Exception {
        var result = temp.resolve("diagnostic.json");
        Files.writeString(result, """
                {"benchmark":"causal-benchmark-v6","benchmarkScope":"DIAGNOSTIC",
                 "sourceDatasetSha256":"dataset-1","stopReason":"IDLE",
                 "candidateManifest":{"stable":true},"runManifest":{"runtimeFingerprint":"diag-1",
                   "effectiveRuntimeManifest":{"fingerprint":"diag-1","effective":{}}},
                 "models":{"extraction":"openai/gpt-5.6-luna","luna":"openai/gpt-5.6-luna",
                           "terra":"openai/gpt-5.6-luna","sol":"openai/gpt-5.6-luna"},
                 "v2Score":{"gatePass":true}}
                """);

        assertThat(CausalBenchmarkLiveGate.requireDiagnostic(result, "dataset-1", json))
                .containsEntry("pass", true);
        assertThatThrownBy(() -> CausalBenchmarkLiveGate.requireDiagnostic(result, "dataset-2", json))
                .hasMessageContaining("same frozen source dataset");
        Files.writeString(result, Files.readString(result).replace("causal-benchmark-v6", "causal-benchmark-v5"));
        assertThatThrownBy(() -> CausalBenchmarkLiveGate.requireDiagnostic(result, "dataset-1", json))
                .hasMessageContaining("same frozen source dataset");
    }

    @Test
    void liveRolesMustCollapseToOneLunaWithoutTerraFailover() {
        var luna = Map.of(
                "extraction",
                "openai/gpt-5.6-luna",
                "luna",
                "openai/gpt-5.6-luna",
                "terra",
                "openai/gpt-5.6-luna",
                "sol",
                "openai/gpt-5.6-luna");
        CausalBenchmarkLiveGate.requireLunaOnly(luna, false);

        assertThatThrownBy(() -> CausalBenchmarkLiveGate.requireLunaOnly(luna, true))
                .hasMessageContaining("Terra provider routing disabled");
    }

    @Test
    void frozenDispatchChannelUsesTheSameDirectedCanonicalClaimRuleAsRuntimePlanning() {
        var source = UUID.randomUUID();
        var target = UUID.randomUUID();

        assertThat(CausalBenchmarkLiveGate.exactRelationDispatchClaim(
                        claim(source, target, "BOUND", true), source, target))
                .isTrue();
        assertThat(CausalBenchmarkLiveGate.exactRelationDispatchClaim(
                        claim(source, target, "PENDING_EFFECT_BINDING", false), source, target))
                .isFalse();
        assertThat(CausalBenchmarkLiveGate.exactRelationDispatchClaim(
                        claim(target, source, "BOUND", true), source, target))
                .isFalse();
    }

    private static RelationClaimEvidence claim(UUID cause, UUID effect, String bindingState, boolean canonical) {
        return new RelationClaimEvidence(
                UUID.randomUUID(),
                cause,
                effect,
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                "publisher",
                Instant.parse("2026-01-01T00:00:00Z"),
                "en",
                "PROPOSITION",
                "",
                "AUTHOR",
                null,
                false,
                null,
                "grounded quote",
                UUID.randomUUID().toString(),
                2,
                true,
                "SUPPORTS",
                bindingState,
                canonical,
                "content",
                0,
                14,
                "quote-hash");
    }

    private static String implicitV6OfflineResult(int finalDecisions, int implicitDecisions) {
        var stages = """
                {"strictEndToEndAccuracy":{"correct":10,"total":10},
                 "finalDecisionCompletion":{"correct":%d,"total":10},
                 "implicitDiscoveryRecall":{"correct":4,"total":4},
                 "implicitMechanismAssemblyRecall":{"correct":4,"total":4},
                 "implicitFinalDecisionRecall":{"correct":%d,"total":4},
                 "hardNegativeFinalAccuracy":{"correct":2,"total":2},
                 "minimumStageCompletion":{"correct":10,"total":10}}
                """.formatted(finalDecisions, implicitDecisions);
        return """
                {"benchmark":"causal-benchmark-v6","frozenStopReason":"IDLE","metamorphicStopReason":"IDLE",
                 "frozenScore":{"gatePass":true,"stageMetrics":%s},
                 "metamorphicScore":{"gatePass":true,"stageMetrics":%s},
                 "materialStability":{"stable":true},"activeRelations":0,"graph":{"causalEdges":0},
                 "cost":{"costStatus":"VERIFIED_ZERO_EXTERNAL_CALLS","estimatedUsd":0,
                         "externalProviderAttemptEvents":0},"runManifest":{"runtimeFingerprint":"offline-v6",
                   "effectiveRuntimeManifest":{"fingerprint":"offline-v6","effective":{}}}}
                """.formatted(stages, stages);
    }
}
