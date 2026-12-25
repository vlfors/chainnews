package dev.vlfors.chainnews.events.internal.application.extraction;

import java.util.Objects;

/**
 * One sentence-sized piece of an article. Offsets are zero-based UTF-16 code
 * unit indices into the original Java {@link String} and use the half-open
 * interval {@code [startOffset, endOffset)}.
 */
public record ArticleSegment(String id, int startOffset, int endOffset, String text) {

    public ArticleSegment {
        Objects.requireNonNull(id, "id must not be null");
        if (id.isBlank()) {
            throw new IllegalArgumentException("id must not be blank");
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
            throw new IllegalArgumentException("text length must match the segment offset range");
        }
    }
}
