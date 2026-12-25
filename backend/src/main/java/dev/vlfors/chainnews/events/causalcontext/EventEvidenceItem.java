package dev.vlfors.chainnews.events.causalcontext;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * One grounded statement supporting an Event membership: the normalized mention
 * statement with its article provenance. Full article text is never exposed.
 */
public record EventEvidenceItem(
        UUID mentionId,
        UUID articleId,
        String publisher,
        Instant publishedAt,
        String language,
        String statement,
        String provenanceFingerprint,
        String contentHash,
        Integer startOffset,
        Integer endOffset,
        String quoteHash) {
    public EventEvidenceItem(
            UUID mentionId,
            UUID articleId,
            String publisher,
            Instant publishedAt,
            String language,
            String statement,
            String provenanceFingerprint) {
        this(
                mentionId,
                articleId,
                publisher,
                publishedAt,
                language,
                statement,
                provenanceFingerprint,
                null,
                null,
                null,
                null);
    }

    public EventEvidenceItem {
        Objects.requireNonNull(mentionId, "mentionId must not be null");
        Objects.requireNonNull(articleId, "articleId must not be null");
        Objects.requireNonNull(publisher, "publisher must not be null");
        Objects.requireNonNull(publishedAt, "publishedAt must not be null");
        Objects.requireNonNull(language, "language must not be null");
        Objects.requireNonNull(statement, "statement must not be null");
        Objects.requireNonNull(provenanceFingerprint, "provenanceFingerprint must not be null");
        if ((startOffset == null) != (endOffset == null)
                || startOffset != null && (startOffset < 0 || endOffset <= startOffset)) {
            throw new IllegalArgumentException("invalid evidence span");
        }
    }
}
