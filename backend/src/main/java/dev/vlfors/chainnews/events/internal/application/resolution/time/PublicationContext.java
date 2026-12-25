package dev.vlfors.chainnews.events.internal.application.resolution.time;

import java.time.Instant;
import java.util.Locale;
import java.util.Objects;

/**
 * Article publication facts used only to anchor relative time expressions
 * that the article itself states; it never replaces an event time.
 */
public record PublicationContext(Instant publishedAt, String language) {

    public PublicationContext {
        Objects.requireNonNull(publishedAt, "publishedAt must not be null");
        Objects.requireNonNull(language, "language must not be null");
        language = language.strip().toLowerCase(Locale.ROOT);
        if (language.isEmpty()) {
            throw new IllegalArgumentException("language must not be blank");
        }
    }
}
