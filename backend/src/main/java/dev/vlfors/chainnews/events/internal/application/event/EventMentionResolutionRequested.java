package dev.vlfors.chainnews.events.internal.application.event;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** Durable request to resolve one already persisted event mention. */
public record EventMentionResolutionRequested(
        UUID eventId,
        UUID correlationId,
        Instant timestamp,
        int schemaVersion,
        UUID mentionId,
        UUID extractionRunId,
        UUID articleId,
        String processingVersion) {

    public static final String EVENT_TYPE = "event-mention.resolution-requested";
    public static final int CURRENT_SCHEMA_VERSION = 2;
    public static final int MAX_PROCESSING_VERSION_LENGTH = 150;

    public EventMentionResolutionRequested(
            UUID eventId,
            UUID correlationId,
            Instant timestamp,
            int schemaVersion,
            UUID mentionId,
            UUID extractionRunId,
            UUID articleId) {
        this(eventId, correlationId, timestamp, schemaVersion, mentionId, extractionRunId, articleId, null);
    }

    public EventMentionResolutionRequested {
        Objects.requireNonNull(eventId, "eventId must not be null");
        Objects.requireNonNull(correlationId, "correlationId must not be null");
        Objects.requireNonNull(timestamp, "timestamp must not be null");
        Objects.requireNonNull(mentionId, "mentionId must not be null");
        Objects.requireNonNull(extractionRunId, "extractionRunId must not be null");
        Objects.requireNonNull(articleId, "articleId must not be null");
        if (schemaVersion < 1 || schemaVersion > CURRENT_SCHEMA_VERSION) {
            throw new IllegalArgumentException("schemaVersion must be supported");
        }
        if (processingVersion != null) {
            processingVersion = processingVersion.strip();
            if (processingVersion.isEmpty() || processingVersion.length() > MAX_PROCESSING_VERSION_LENGTH) {
                throw new IllegalArgumentException(
                        "processingVersion must contain 1.." + MAX_PROCESSING_VERSION_LENGTH + " characters");
            }
        }
    }
}
