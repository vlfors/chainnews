package dev.vlfors.chainnews.events.internal.application.embedding;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * A validated embedding of one exact versioned mention representation.
 */
public record EventMentionEmbedding(
        UUID id,
        EventMentionEmbeddingIdentity identity,
        String representation,
        List<Float> vector,
        Integer inputTokens) {

    /** Embedding whose provider usage is unknown (REL-32). */
    public EventMentionEmbedding(
            UUID id, EventMentionEmbeddingIdentity identity, String representation, List<Float> vector) {
        this(id, identity, representation, vector, null);
    }

    public EventMentionEmbedding {
        Objects.requireNonNull(id, "id must not be null");
        Objects.requireNonNull(identity, "identity must not be null");
        if (representation == null || representation.isBlank()) {
            throw new IllegalArgumentException("representation must not be blank");
        }
        vector = List.copyOf(Objects.requireNonNull(vector, "vector must not be null"));
        if (vector.isEmpty()) {
            throw new IllegalArgumentException("vector must not be empty");
        }
        var hasNonZeroValue = false;
        for (var value : vector) {
            Objects.requireNonNull(value, "vector must not contain null");
            if (!Float.isFinite(value)) {
                throw new IllegalArgumentException("vector must contain only finite values");
            }
            hasNonZeroValue |= value != 0.0F;
        }
        if (!hasNonZeroValue) {
            throw new IllegalArgumentException("vector norm must be positive");
        }
    }

    public int dimensions() {
        return vector.size();
    }
}
