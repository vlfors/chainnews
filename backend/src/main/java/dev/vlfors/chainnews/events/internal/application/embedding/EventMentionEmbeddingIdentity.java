package dev.vlfors.chainnews.events.internal.application.embedding;

import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Logical key that makes mention embedding persistence idempotent.
 */
public record EventMentionEmbeddingIdentity(
        UUID mentionId,
        long classificationVersion,
        String representationVersion,
        String representationHash,
        String provider,
        String model,
        String modelVersion) {

    private static final Pattern SHA_256 = Pattern.compile("[0-9a-f]{64}");

    public EventMentionEmbeddingIdentity {
        Objects.requireNonNull(mentionId, "mentionId must not be null");
        if (classificationVersion <= 0) {
            throw new IllegalArgumentException("classificationVersion must be positive");
        }
        representationVersion = requireText(representationVersion, "representationVersion");
        representationHash = requireText(representationHash, "representationHash");
        provider = requireText(provider, "provider");
        model = requireText(model, "model");
        modelVersion = requireText(modelVersion, "modelVersion");
        if (!SHA_256.matcher(representationHash).matches()) {
            throw new IllegalArgumentException("representationHash must be a lowercase SHA-256 value");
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
