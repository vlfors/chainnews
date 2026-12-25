package dev.vlfors.chainnews.ingestion.internal.application.event;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

public record NewsReceived(
        UUID eventId,
        UUID correlationId,
        UUID causationId,
        Instant timestamp,
        int schemaVersion,
        UUID ingestionRunId,
        UUID articleId) {

    public static final String EVENT_TYPE = "news.received";
    public static final int CURRENT_SCHEMA_VERSION = 1;

    public NewsReceived {
        Objects.requireNonNull(eventId, "eventId must not be null");
        Objects.requireNonNull(correlationId, "correlationId must not be null");
        Objects.requireNonNull(timestamp, "timestamp must not be null");
        Objects.requireNonNull(ingestionRunId, "ingestionRunId must not be null");
        Objects.requireNonNull(articleId, "articleId must not be null");
        if (schemaVersion < 1) {
            throw new IllegalArgumentException("schemaVersion must be positive");
        }
    }
}
