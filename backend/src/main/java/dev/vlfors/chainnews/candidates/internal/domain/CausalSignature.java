package dev.vlfors.chainnews.candidates.internal.domain;

import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * REL-72: versioned impact or exposure signature. Classes are the retrieval key.
 * The text of an article is not this signature.
 */
public record CausalSignature(
        UUID eventId,
        Role role,
        String generatorVersion,
        List<String> classes,
        String direction,
        List<String> mechanisms,
        String horizon,
        String evidenceFingerprint) {
    public static final String GENERATOR_VERSION = "impact-signature-v1";

    public enum Role {
        IMPACT,
        EXPOSURE
    }

    public CausalSignature {
        Objects.requireNonNull(eventId, "eventId must not be null");
        Objects.requireNonNull(role, "role must not be null");
        generatorVersion = required(generatorVersion);
        classes = clean(classes);
        if (classes.isEmpty()) throw new IllegalArgumentException("a signature names at least one class");
        direction = required(direction);
        mechanisms = clean(mechanisms);
        horizon = required(horizon);
        evidenceFingerprint = required(evidenceFingerprint);
    }

    public String canonical() {
        return String.join(
                "|",
                "causal-signature-v1",
                role.name(),
                generatorVersion,
                eventId.toString(),
                String.join(",", classes),
                direction,
                String.join(",", mechanisms),
                horizon,
                evidenceFingerprint);
    }

    public Fingerprint fingerprint() {
        return Fingerprint.sha256(canonical());
    }

    public int overlap(CausalSignature other) {
        var theirs = other.classes().stream().collect(Collectors.toSet());
        return (int) classes.stream().filter(theirs::contains).count();
    }

    private static List<String> clean(List<String> values) {
        Objects.requireNonNull(values, "values must not be null");
        if (values.stream().anyMatch(value -> value == null || value.isBlank())) {
            throw new IllegalArgumentException("signature values must be non-blank");
        }
        return values.stream()
                .map(value -> value.strip().toLowerCase())
                .distinct()
                .sorted()
                .toList();
    }

    private static String required(String value) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException("signature field must be non-blank");
        return value.strip();
    }
}
