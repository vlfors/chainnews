package dev.vlfors.chainnews.causality.internal.application.analysis;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * Batch-local short refs and their canonical values. Stored next to the immutable batch;
 * the model only ever sees and returns refs.
 */
public final class LocalRefs {
    private final Map<String, String> byRef = new LinkedHashMap<>();
    private final Map<String, String> byValue = new LinkedHashMap<>();

    public String assign(String prefix, String canonical) {
        var key = prefix + "|" + canonical;
        var existing = byValue.get(key);
        if (existing != null) return existing;
        var ref = prefix
                + (byValue.keySet().stream()
                                .filter(it -> it.startsWith(prefix + "|"))
                                .count()
                        + 1);
        byValue.put(key, ref);
        byRef.put(ref, canonical);
        return ref;
    }

    public Optional<String> resolve(String ref) {
        return Optional.ofNullable(byRef.get(ref));
    }

    public Map<String, String> asMap() {
        return Map.copyOf(byRef);
    }
}
