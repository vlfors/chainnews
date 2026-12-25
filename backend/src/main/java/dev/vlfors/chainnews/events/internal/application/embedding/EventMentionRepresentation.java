package dev.vlfors.chainnews.events.internal.application.embedding;

import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Exact, versioned text sent to an embedding model.
 */
public record EventMentionRepresentation(String version, String hash, String content) {

    private static final Pattern SHA_256 = Pattern.compile("[0-9a-f]{64}");

    public EventMentionRepresentation {
        version = requireText(version, "version");
        hash = requireText(hash, "hash");
        content = requireText(content, "content");
        if (!SHA_256.matcher(hash).matches()) {
            throw new IllegalArgumentException("hash must be a lowercase SHA-256 value");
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
