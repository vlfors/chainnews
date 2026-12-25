package dev.vlfors.chainnews.events.internal.application.extraction;

import java.util.Objects;

/**
 * Audit of one extractor draft that failed the trust boundary and was left
 * out of the stored result. Other mentions of the same article are kept.
 *
 * <p>{@code draftIndex} is the position in the extractor response, not a
 * stored mention index.</p>
 */
public record RejectedEventMention(int draftIndex, EventType type, String reason) {

    public RejectedEventMention {
        if (draftIndex < 0) {
            throw new IllegalArgumentException("draftIndex must not be negative");
        }
        Objects.requireNonNull(reason, "reason must not be null");
    }
}
