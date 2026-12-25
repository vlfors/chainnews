package dev.vlfors.chainnews.events.internal.application.embedding;

import java.util.Locale;
import java.util.Objects;

/**
 * Stable identity and optional dimensional contract of an embedding model.
 */
public record EmbeddingGeneratorDescriptor(
        String provider, String model, String modelVersion, Integer expectedDimensions) {

    public EmbeddingGeneratorDescriptor {
        provider = requireText(provider, "provider").toLowerCase(Locale.ROOT);
        model = requireText(model, "model");
        modelVersion = requireText(modelVersion, "modelVersion");
        if (expectedDimensions != null && expectedDimensions <= 0) {
            throw new IllegalArgumentException("expectedDimensions must be positive when configured");
        }
    }

    private static String requireText(String value, String name) {
        Objects.requireNonNull(value, name + " must not be null");
        var normalized = value.strip();
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return normalized;
    }
}
