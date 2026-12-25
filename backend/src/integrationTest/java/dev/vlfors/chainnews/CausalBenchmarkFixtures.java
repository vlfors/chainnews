package dev.vlfors.chainnews;

import org.springframework.core.io.ClassPathResource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;

public final class CausalBenchmarkFixtures {
    static final String DEFAULT_SET = "benchmark-set-v6.json";
    static final String VERSION = "causal-benchmark-v6";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private CausalBenchmarkFixtures() {}

    static JsonNode read(String name) {
        try {
            return JSON.readTree(new ClassPathResource(name).getContentAsByteArray());
        } catch (IOException failure) {
            throw new UncheckedIOException("Cannot read benchmark resource " + name, failure);
        }
    }

    // The freeze check verifies both the JSON content and the original file bytes.
    static Path path(String name) throws IOException {
        return new ClassPathResource(name).getFile().toPath();
    }

    public static Path dataset(String configuredPath) throws IOException {
        return configuredPath.isBlank() ? path(DEFAULT_SET) : Path.of(configuredPath);
    }

    public static JsonNode validatedDataset(Path path) throws IOException {
        var dataset = JSON.readTree(Files.readString(path));
        var problems = CausalBenchmarkSetValidator.validate(dataset);
        if (!problems.isEmpty()) {
            throw new IllegalStateException("Benchmark set " + path + " is inconsistent: " + problems);
        }
        return dataset;
    }

    static Path reportRoot(Path dataset) throws IOException {
        var directory = dataset.toAbsolutePath().normalize().getParent();
        if (directory.equals(path(DEFAULT_SET).getParent())
                || directory.equals(Path.of("src/integrationTest/resources").toAbsolutePath())) {
            return Path.of("../reporting test/2026-11-09-causal-benchmark");
        }
        return directory;
    }
}
