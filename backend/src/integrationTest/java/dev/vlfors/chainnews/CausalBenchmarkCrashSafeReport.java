package dev.vlfors.chainnews;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Crash-safe raw checkpoint and deterministic offline scorer for paid benchmark reports. */
final class CausalBenchmarkCrashSafeReport {
    static final String CONTRACT = "crash-safe-benchmark-report-v1";

    private CausalBenchmarkCrashSafeReport() {}

    static Map<String, Object> pending(Map<String, Object> report, String rawArtifact) {
        var result = new LinkedHashMap<String, Object>(report);
        result.put("reporting", reporting(result, "PENDING", "NOT_EVALUATED", rawArtifact));
        return result;
    }

    static Map<String, Object> score(JsonNode dataset, Map<String, Object> raw) {
        var result = new LinkedHashMap<String, Object>(raw);
        var inputs = map(raw.get("scoringInputs"));
        var pairRows = rows(raw.get("pairs"));
        var stopReason = String.valueOf(raw.getOrDefault("stopReason", "MISSING"));
        var score = CausalBenchmarkV2Score.finish(
                CausalBenchmarkV2Score.score(dataset, CausalBenchmarkV2Score.fromPairRows(pairRows)), stopReason);

        var shadow = map(inputs.get("shadow"));
        CausalBenchmarkV2Score.applyShadowGate(
                score,
                number(shadow.get("storedAccepts")),
                number(shadow.get("shadowSuppressedAccepts")),
                number(shadow.get("activePostgreSqlRelations")),
                number(shadow.get("activeNeo4jEdges")),
                strings(shadow.get("offendingRelationIds")));
        CausalBenchmarkV2Score.applyAcceptedRelationAuditGate(score, map(inputs.get("acceptedRelationAudit")));
        CausalBenchmarkV2Score.applyCandidateManifestGate(
                score, Boolean.TRUE.equals(inputs.get("candidateManifestStable")));
        CausalBenchmarkV2Score.applyTechnicalCompletionGate(score, map(inputs.get("technicalCompletion")));
        if ("causal-benchmark-v5".equals(dataset.path("version").asString())
                || "causal-benchmark-v6".equals(dataset.path("version").asString())) {
            CausalBenchmarkV2Score.applyStrictQualityGate(score);
        }
        var cost = map(raw.get("cost"));
        CausalBenchmarkV2Score.applyCostReconciliationGate(score, cost);
        result.put("v2Score", score);
        if (CausalBenchmarkRel143Freeze.applies(dataset)) {
            result.put(
                    "topicFamilyReport",
                    CausalBenchmarkRel143TopicReport.create(
                            dataset,
                            pairRows,
                            score,
                            cost,
                            stopReason,
                            elapsed(raw),
                            CausalBenchmarkRel143TopicReport.Mode.PAID));
        }
        result.put(
                "reporting",
                reporting(
                        result,
                        "COMPLETED",
                        Boolean.TRUE.equals(score.get("gatePass")) ? "PASSED" : "FAILED",
                        rawArtifact(raw)));
        return result;
    }

    static Map<String, Object> notApplicable(Map<String, Object> raw) {
        var result = new LinkedHashMap<String, Object>(raw);
        result.put("reporting", reporting(result, "NOT_APPLICABLE", "NOT_APPLICABLE", rawArtifact(raw)));
        return result;
    }

    static Map<String, Object> failed(Map<String, Object> raw, RuntimeException failure) {
        var result = new LinkedHashMap<String, Object>(raw);
        var detail = new LinkedHashMap<String, Object>();
        detail.put("type", failure.getClass().getName());
        detail.put("message", firstLine(failure.getMessage()));
        result.put("scoringFailure", Map.copyOf(detail));
        result.put("reporting", reporting(result, "FAILED", "INVALID", rawArtifact(raw)));
        return result;
    }

    static void write(ObjectMapper json, Path target, Map<String, Object> report) throws IOException {
        var absolute = target.toAbsolutePath().normalize();
        Files.createDirectories(absolute.getParent());
        var temporary = absolute.resolveSibling(absolute.getFileName() + ".tmp");
        Files.writeString(temporary, json.writeValueAsString(report));
        try {
            Files.move(temporary, absolute, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException unsupported) {
            Files.move(temporary, absolute, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static Map<String, Object> reporting(
            Map<String, Object> report, String scoringStatus, String qualityStatus, String rawArtifact) {
        var status = new LinkedHashMap<String, Object>();
        status.put("contract", CONTRACT);
        status.put("pipelineStatus", "IDLE".equals(report.get("stopReason")) ? "COMPLETED" : "INCOMPLETE");
        status.put("pipelineOutcome", String.valueOf(report.getOrDefault("stopReason", "MISSING")));
        status.put("scoringStatus", scoringStatus);
        status.put("qualityStatus", qualityStatus);
        status.put("rawArtifact", rawArtifact);
        status.put("offlineRecoverySupported", true);
        return Map.copyOf(status);
    }

    private static String rawArtifact(Map<String, Object> raw) {
        var reporting = map(raw.get("reporting"));
        return String.valueOf(reporting.getOrDefault("rawArtifact", "raw-results.json"));
    }

    private static Duration elapsed(Map<String, Object> raw) {
        try {
            return Duration.between(
                    Instant.parse(String.valueOf(raw.get("startedAt"))),
                    Instant.parse(String.valueOf(raw.get("finishedAt"))));
        } catch (DateTimeParseException | NullPointerException invalid) {
            return Duration.ZERO;
        }
    }

    private static long number(Object value) {
        return value instanceof Number number ? number.longValue() : 0L;
    }

    private static String firstLine(String value) {
        if (value == null || value.isBlank()) return "No message";
        return value.lines().findFirst().orElse("No message");
    }

    private static Map<String, Object> map(Object value) {
        if (!(value instanceof Map<?, ?> source)) return Map.of();
        var result = new LinkedHashMap<String, Object>();
        source.forEach((key, field) -> result.put(String.valueOf(key), field));
        return result;
    }

    private static List<Map<String, Object>> rows(Object value) {
        if (!(value instanceof List<?> source)) return List.of();
        var result = new ArrayList<Map<String, Object>>();
        for (var item : source) {
            if (item instanceof Map<?, ?>) result.add(map(item));
        }
        return List.copyOf(result);
    }

    private static List<String> strings(Object value) {
        if (!(value instanceof List<?> source)) return List.of();
        return source.stream().map(String::valueOf).toList();
    }
}
