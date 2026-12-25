package dev.vlfors.chainnews.events.internal.adapter.messaging;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** Wire contract consumed from the ingestion outbox without module coupling. */
record NewsReceivedMessage(
        UUID eventId,
        UUID correlationId,
        UUID causationId,
        Instant timestamp,
        int schemaVersion,
        UUID ingestionRunId,
        UUID articleId) {

    static final String EVENT_TYPE = "news.received";
    static final int CURRENT_SCHEMA_VERSION = 1;

    NewsReceivedMessage {
        Objects.requireNonNull(eventId, "eventId must not be null");
        Objects.requireNonNull(correlationId, "correlationId must not be null");
        Objects.requireNonNull(timestamp, "timestamp must not be null");
        Objects.requireNonNull(ingestionRunId, "ingestionRunId must not be null");
        Objects.requireNonNull(articleId, "articleId must not be null");
    }
}
