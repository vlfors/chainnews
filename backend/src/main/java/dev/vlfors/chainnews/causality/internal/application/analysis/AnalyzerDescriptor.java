package dev.vlfors.chainnews.causality.internal.application.analysis;

import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/** Analyzer type, semantic version and deterministic parameters. */
public record AnalyzerDescriptor(String type, String version, Map<String, String> parameters) {
    public AnalyzerDescriptor {
        Objects.requireNonNull(type, "type must not be null");
        Objects.requireNonNull(version, "version must not be null");
        parameters = Map.copyOf(new TreeMap<>(parameters));
    }

    public String canonical() {
        return type + "@" + version + new TreeMap<>(parameters);
    }
}
