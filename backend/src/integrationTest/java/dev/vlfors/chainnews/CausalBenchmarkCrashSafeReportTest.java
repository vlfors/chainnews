package dev.vlfors.chainnews;

import org.assertj.core.api.InstanceOfAssertFactories;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class CausalBenchmarkCrashSafeReportTest {
    private final ObjectMapper json =
            JsonMapper.builder().enable(SerializationFeature.INDENT_OUTPUT).build();

    @Test
    void serializedRawCheckpointCanBeScoredWithoutDatabaseOrProvider(@TempDir Path directory) throws Exception {
        var dataset = ScriptedBenchmarkChat.readSet();
        var rows = new ArrayList<Map<String, Object>>();
        for (var pair : dataset.path("pairs")) {
            var row = new LinkedHashMap<String, Object>();
            var verdict = switch (pair.path("expectedDecision").asString()) {
                case "ACCEPT" -> "ACCEPTED_LLM_SHADOW";
                case "DEFER" -> "DEFERRED";
                default -> "NO_DECISION";
            };
            var implicit = "IMPLICIT_MECHANISM".equals(pair.path("inferenceMode").asString());
            row.put("id", pair.path("id").asString());
            row.put("stage", "NO_DECISION".equals(verdict) ? "NO_CANDIDATE" : "REVIEWED");
            row.put("best", Map.of("verdict", verdict));
            row.put("channel", null);
            row.put("rank", 1);
            row.put("evidenceLevel", pair.path("evidenceLevel").asString(null));
            row.put("funnelLoss", "COMPLETE");
            row.put("canonicalProposition", pair.path("explicitEndToEndClaim").asBoolean(false));
            row.put("proposition", pair.path("explicitEndToEndClaim").asBoolean(false));
            if (implicit) {
                row.put("finalPathAudit", Map.of("status", "FOUND"));
                row.put("finalPathAuditAccepted", true);
            }
            rows.add(row);
        }

        var shadow = Map.<String, Object>of(
                "storedAccepts", 6L,
                "shadowSuppressedAccepts", 6L,
                "activePostgreSqlRelations", 0L,
                "activeNeo4jEdges", 0L,
                "offendingRelationIds", List.of());
        var acceptedAudit = Map.<String, Object>of(
                "falsePositiveCases", List.of(),
                "unresolvedCases", List.of());
        var scoringInputs = Map.<String, Object>of(
                "shadow",
                shadow,
                "acceptedRelationAudit",
                acceptedAudit,
                "candidateManifestStable",
                true,
                "technicalCompletion",
                Map.of());
        var raw = new LinkedHashMap<String, Object>();
        raw.put("benchmark", dataset.path("version").asString());
        raw.put("startedAt", "2026-11-30T08:00:00Z");
        raw.put("finishedAt", "2026-11-30T08:01:00Z");
        raw.put("stopReason", "IDLE");
        raw.put("pairs", rows);
        raw.put("scoringInputs", scoringInputs);
        raw.put("cost", Map.of("costStatus", "ESTIMATED", "estimatedUsd", 0.25));
        var pending = CausalBenchmarkCrashSafeReport.pending(raw, "raw-results.json");
        var rawPath = directory.resolve("raw-results.json");
        CausalBenchmarkCrashSafeReport.write(json, rawPath, pending);

        @SuppressWarnings("unchecked")
        var reloaded = (Map<String, Object>) json.readValue(Files.readString(rawPath), LinkedHashMap.class);
        var recovered = CausalBenchmarkCrashSafeReport.score(dataset, reloaded);
        CausalBenchmarkCrashSafeReport.write(json, directory.resolve("results.json"), recovered);

        assertThat(rawPath).isRegularFile();
        assertThat(directory.resolve("results.json")).isRegularFile();
        assertThat(recovered.get("reporting"))
                .asInstanceOf(InstanceOfAssertFactories.MAP)
                .containsEntry("scoringStatus", "COMPLETED")
                .containsEntry("qualityStatus", "PASSED")
                .containsEntry("offlineRecoverySupported", true);
        @SuppressWarnings("unchecked")
        var score = (Map<String, Object>) recovered.get("v2Score");
        assertThat(score).containsEntry("gatePass", true);
        assertThat(score.get("decisionPrecision"))
                .asInstanceOf(InstanceOfAssertFactories.MAP)
                .containsEntry("byChannel", Map.of("UNATTRIBUTED", 6));
    }

    @Test
    void scoringFailureStillProducesTruthfulRecoverableResult() {
        var raw = CausalBenchmarkCrashSafeReport.pending(Map.of("stopReason", "IDLE"), "raw-results.json");

        var failed = CausalBenchmarkCrashSafeReport.failed(raw, new NullPointerException("channel\nsecret tail"));

        assertThat(failed.get("reporting"))
                .asInstanceOf(InstanceOfAssertFactories.MAP)
                .containsEntry("scoringStatus", "FAILED")
                .containsEntry("qualityStatus", "INVALID")
                .containsEntry("offlineRecoverySupported", true);
        assertThat(failed.get("scoringFailure"))
                .asInstanceOf(InstanceOfAssertFactories.MAP)
                .containsEntry("type", NullPointerException.class.getName())
                .containsEntry("message", "channel");
    }
}
