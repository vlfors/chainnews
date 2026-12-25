package dev.vlfors.chainnews.events.internal.adapter.messaging;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Durable request to extract an already processed article again. It has its
 * own event type and ID; the original {@code news.received} event is never
 * replayed.
 */
record ArticleReextractionRequestedMessage(
        UUID eventId,
        UUID correlationId,
        UUID causationId,
        Instant timestamp,
        int schemaVersion,
        UUID articleId,
        UUID supersededRunId,
        UUID extractionFingerprintId) {

    static final String AGGREGATE_TYPE = "ARTICLE_EXTRACTION";
    static final String EVENT_TYPE_PREFIX = "article.reextraction-requested.";
    static final int CURRENT_SCHEMA_VERSION = 1;

    ArticleReextractionRequestedMessage {
        Objects.requireNonNull(eventId, "eventId must not be null");
        Objects.requireNonNull(correlationId, "correlationId must not be null");
        Objects.requireNonNull(timestamp, "timestamp must not be null");
        Objects.requireNonNull(articleId, "articleId must not be null");
        Objects.requireNonNull(supersededRunId, "supersededRunId must not be null");
        Objects.requireNonNull(extractionFingerprintId, "extractionFingerprintId must not be null");
    }

    static String eventType(ExtractionFingerprint fingerprint) {
        return EVENT_TYPE_PREFIX + fingerprint.id();
    }
}
