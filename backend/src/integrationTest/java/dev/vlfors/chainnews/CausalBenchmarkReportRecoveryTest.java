package dev.vlfors.chainnews;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/** Operator entry point for rebuilding results.json from raw-results.json with zero provider calls. */
@EnabledIfEnvironmentVariable(named = "CHAINNEWS_BENCHMARK_RECOVERY_RAW", matches = ".+")
@EnabledIfEnvironmentVariable(named = "CHAINNEWS_BENCHMARK_RECOVERY_SET", matches = ".+")
class CausalBenchmarkReportRecoveryTest {
    private final ObjectMapper json =
            JsonMapper.builder().enable(SerializationFeature.INDENT_OUTPUT).build();

    @Test
    void recoverFinalReportOffline() throws Exception {
        var rawPath = Path.of(System.getenv("CHAINNEWS_BENCHMARK_RECOVERY_RAW"))
                .toAbsolutePath()
                .normalize();
        var datasetPath = Path.of(System.getenv("CHAINNEWS_BENCHMARK_RECOVERY_SET"))
                .toAbsolutePath()
                .normalize();
        var configuredOutput = System.getenv("CHAINNEWS_BENCHMARK_RECOVERY_OUTPUT");
        var output = configuredOutput == null || configuredOutput.isBlank()
                ? rawPath.resolveSibling("results.json")
                : Path.of(configuredOutput).toAbsolutePath().normalize();
        var dataset = json.readTree(Files.readString(datasetPath));
        @SuppressWarnings("unchecked")
        var raw = (Map<String, Object>) json.readValue(Files.readString(rawPath), LinkedHashMap.class);
        var result = CausalBenchmarkCrashSafeReport.score(dataset, raw);
        CausalBenchmarkCrashSafeReport.write(json, output, result);
        System.out.println("BENCHMARK RECOVERED RESULTS: " + output);
    }
}
