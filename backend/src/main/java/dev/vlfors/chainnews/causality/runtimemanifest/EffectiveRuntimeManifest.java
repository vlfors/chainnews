package dev.vlfors.chainnews.causality.runtimemanifest;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.TreeSet;

/** Secret-free snapshot of the material configuration that produced a causal decision. */
public final class EffectiveRuntimeManifest {
    public static final String VERSION = "effective-causal-runtime-v1";

    private final Map<String, Object> provenance;
    private final Map<String, Object> effective;
    private final String fingerprint;

    public EffectiveRuntimeManifest(Map<String, ?> provenance, Map<String, ?> effective) {
        this.provenance = immutableMap(provenance);
        this.effective = immutableMap(effective);
        this.fingerprint = sha256(canonical(this.effective));
    }

    public Map<String, Object> provenance() {
        return provenance;
    }

    public Map<String, Object> effective() {
        return effective;
    }

    /** Stable semantic fingerprint. Provenance and run identifiers deliberately do not affect it. */
    public String fingerprint() {
        return fingerprint;
    }

    public Map<String, Object> document() {
        var result = new LinkedHashMap<String, Object>();
        result.put("version", VERSION);
        result.put("provenance", provenance);
        result.put("effective", effective);
        result.put("fingerprint", fingerprint);
        return Map.copyOf(result);
    }

    public EffectiveRuntimeManifest withProvenance(Map<String, ?> additional) {
        var merged = new TreeMap<String, Object>(provenance);
        additional.forEach((key, value) -> merged.put(key, immutableValue(value)));
        return new EffectiveRuntimeManifest(merged, effective);
    }

    /** Material, path-addressed differences suitable for a gate failure or machine-readable report. */
    public List<Change> diff(EffectiveRuntimeManifest tested) {
        Objects.requireNonNull(tested, "tested manifest must not be null");
        var actualValues = flatten(effective);
        var testedValues = flatten(tested.effective);
        var paths = new TreeSet<String>();
        paths.addAll(actualValues.keySet());
        paths.addAll(testedValues.keySet());
        var changes = new ArrayList<Change>();
        for (var path : paths) {
            var actual = actualValues.get(path);
            var expected = testedValues.get(path);
            if (!Objects.equals(actual, expected)) changes.add(new Change(path, expected, actual));
        }
        return List.copyOf(changes);
    }

    public void requireCompatibleFingerprint(String testedFingerprint) {
        if (testedFingerprint == null || testedFingerprint.isBlank()) {
            throw new IllegalStateException("tested runtime fingerprint is required for the production gate");
        }
        if (!fingerprint.equalsIgnoreCase(testedFingerprint.strip())) {
            throw new IllegalStateException("effective runtime fingerprint mismatch: tested="
                    + testedFingerprint.strip() + ", actual=" + fingerprint);
        }
    }

    public record Change(String path, Object tested, Object actual) {}

    private static Map<String, Object> immutableMap(Map<String, ?> source) {
        Objects.requireNonNull(source, "manifest map must not be null");
        var sorted = new TreeMap<String, Object>();
        source.forEach((key, value) -> sorted.put(Objects.requireNonNull(key), immutableValue(value)));
        return Collections.unmodifiableMap(sorted);
    }

    private static Object immutableValue(Object value) {
        if (value instanceof Map<?, ?> map) {
            var converted = new TreeMap<String, Object>();
            map.forEach((key, item) -> converted.put(String.valueOf(key), immutableValue(item)));
            return Collections.unmodifiableMap(converted);
        }
        if (value instanceof Iterable<?> values) {
            var converted = new ArrayList<>();
            values.forEach(item -> converted.add(immutableValue(item)));
            return List.copyOf(converted);
        }
        return value;
    }

    private static Map<String, Object> flatten(Map<String, Object> source) {
        var result = new TreeMap<String, Object>();
        flatten("", source, result);
        return result;
    }

    private static void flatten(String prefix, Object value, Map<String, Object> target) {
        if (value instanceof Map<?, ?> map) {
            map.forEach(
                    (key, item) -> flatten(prefix.isEmpty() ? String.valueOf(key) : prefix + "." + key, item, target));
        } else if (value instanceof List<?> list) {
            for (int index = 0; index < list.size(); index++)
                flatten(prefix + "[" + index + "]", list.get(index), target);
        } else {
            target.put(prefix, value);
        }
    }

    private static String canonical(Map<String, Object> source) {
        return flatten(source).entrySet().stream()
                .map(entry -> escape(entry.getKey()) + "=" + typed(entry.getValue()))
                .reduce((left, right) -> left + "\n" + right)
                .orElse("");
    }

    private static String typed(Object value) {
        if (value == null) return "null:";
        if (value instanceof Boolean) return "bool:" + value;
        if (value instanceof Number) return "number:" + value;
        return "string:" + escape(String.valueOf(value));
    }

    private static String escape(String value) {
        return value.replace("\\", "\\\\").replace("\n", "\\n").replace("=", "\\=");
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
