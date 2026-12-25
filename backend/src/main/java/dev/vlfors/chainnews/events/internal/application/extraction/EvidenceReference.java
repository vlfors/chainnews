package dev.vlfors.chainnews.events.internal.application.extraction;

import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Stable reference to an exact fragment of an immutable article snapshot.
 * Offsets are zero-based UTF-16 code unit indices into the original Java
 * {@link String} and use the half-open interval
 * {@code [startOffset, endOffset)}.
 */
public record EvidenceReference(UUID articleId, String contentHash, int startOffset, int endOffset, String text) {

    private static final Pattern SHA_256 = Pattern.compile("[0-9a-f]{64}");

    public EvidenceReference {
        Objects.requireNonNull(articleId, "articleId must not be null");
        Objects.requireNonNull(contentHash, "contentHash must not be null");
        if (!SHA_256.matcher(contentHash).matches()) {
            throw new IllegalArgumentException("contentHash must be a lowercase SHA-256 value");
        }
        if (startOffset < 0) {
            throw new IllegalArgumentException("startOffset must not be negative");
        }
        if (endOffset <= startOffset) {
            throw new IllegalArgumentException("endOffset must be greater than startOffset");
        }
        if (text == null || text.isBlank()) {
            throw new IllegalArgumentException("text must not be blank");
        }
        if (text.length() != endOffset - startOffset) {
            throw new IllegalArgumentException("text length must match the referenced offset range");
        }
    }
}
