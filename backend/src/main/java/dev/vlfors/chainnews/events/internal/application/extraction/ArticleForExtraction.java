package dev.vlfors.chainnews.events.internal.application.extraction;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;

/**
 * Immutable article snapshot supplied to event extraction.
 *
 * <p>The content is deliberately not normalized because evidence offsets must
 * continue to point at the exact source text. The publication timestamp is
 * context for interpreting relative expressions from the article; it must not
 * be used as the event time when the article does not state one.</p>
 */
public record ArticleForExtraction(
        UUID articleId, String title, Instant publishedAt, String language, String content, UUID paidWorkId) {

    public ArticleForExtraction(UUID articleId, String title, Instant publishedAt, String language, String content) {
        this(articleId, title, publishedAt, language, content, articleId);
    }

    public ArticleForExtraction {
        Objects.requireNonNull(articleId, "articleId must not be null");
        title = requireText(title, "title");
        Objects.requireNonNull(publishedAt, "publishedAt must not be null");
        language = requireText(language, "language").toLowerCase(Locale.ROOT);
        if (content == null || content.isBlank()) {
            throw new IllegalArgumentException("content must not be blank");
        }
        Objects.requireNonNull(paidWorkId, "paidWorkId must not be null");
    }

    public ArticleForExtraction forPaidWork(UUID workId) {
        return new ArticleForExtraction(
                articleId, title, publishedAt, language, content, Objects.requireNonNull(workId));
    }

    public String contentHash() {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(content.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is not available", exception);
        }
    }

    private static String requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return value.strip();
    }
}
