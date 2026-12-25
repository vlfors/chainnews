package dev.vlfors.chainnews.ingestion.internal.domain;

import java.net.URI;
import java.time.Instant;
import java.util.Locale;
import java.util.Objects;

public record NewsArticle(
        String providerExternalId,
        URI originalUrl,
        URI canonicalUrl,
        String title,
        String publisher,
        Instant publishedAt,
        String content,
        String language) {

    /** Column limits of {@code articles}/{@code article_deliveries}; external providers do not respect them. */
    public static final int MAX_PUBLISHER_LENGTH = 255;

    public static final int MAX_PROVIDER_EXTERNAL_ID_LENGTH = 512;
    public static final int MAX_LANGUAGE_LENGTH = 16;

    public NewsArticle {
        if (providerExternalId != null) {
            // An identifier is never truncated: two different ids could collide.
            providerExternalId = requireMaxLength(
                    requireText(providerExternalId, "providerExternalId"),
                    MAX_PROVIDER_EXTERNAL_ID_LENGTH,
                    "providerExternalId");
        }
        originalUrl = requireHttpUri(originalUrl, "originalUrl");
        canonicalUrl = requireHttpUri(canonicalUrl, "canonicalUrl");
        title = requireText(title, "title");
        publisher = truncate(requireText(publisher, "publisher"), MAX_PUBLISHER_LENGTH);
        publishedAt = Objects.requireNonNull(publishedAt, "publishedAt must not be null");
        content = requireText(content, "content");
        language = requireMaxLength(
                requireText(language, "language").toLowerCase(Locale.ROOT), MAX_LANGUAGE_LENGTH, "language");
    }

    private static URI requireHttpUri(URI value, String field) {
        Objects.requireNonNull(value, field + " must not be null");
        if (value.getHost() == null
                || (!"http".equalsIgnoreCase(value.getScheme()) && !"https".equalsIgnoreCase(value.getScheme()))) {
            throw new IllegalArgumentException(field + " must be an absolute HTTP URL");
        }
        return value;
    }

    private static String requireText(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return value.strip();
    }

    private static String requireMaxLength(String value, int max, String field) {
        if (value.codePointCount(0, value.length()) > max) {
            throw new IllegalArgumentException(field + " exceeds " + max + " characters");
        }
        return value;
    }

    /** A display name may be shortened; cuts on a code-point boundary so no surrogate pair is split. */
    private static String truncate(String value, int max) {
        if (value.codePointCount(0, value.length()) <= max) return value;
        return value.substring(0, value.offsetByCodePoints(0, max)).strip();
    }
}
