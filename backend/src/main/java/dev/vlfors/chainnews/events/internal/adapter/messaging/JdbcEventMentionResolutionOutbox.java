package dev.vlfors.chainnews.events.internal.adapter.messaging;

import dev.vlfors.chainnews.events.internal.application.event.EventMentionResolutionRequested;
import dev.vlfors.chainnews.events.internal.application.port.EventMentionResolutionRequestPublisher;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.sql.Types;
import java.time.ZoneOffset;

/** Adds resolution requests to the shared transactional outbox. */
@Repository
class JdbcEventMentionResolutionOutbox implements EventMentionResolutionRequestPublisher {

    private static final String AGGREGATE_TYPE = "EVENT_MENTION";

    private final JdbcClient jdbcClient;
    private final ObjectMapper objectMapper;
    private final EventResolutionMessagingProperties properties;
    private final EventResolutionProcessingVersion processingVersion;

    JdbcEventMentionResolutionOutbox(
            JdbcClient jdbcClient,
            ObjectMapper objectMapper,
            EventResolutionMessagingProperties properties,
            EventResolutionProcessingVersion processingVersion) {
        this.jdbcClient = jdbcClient;
        this.objectMapper = objectMapper;
        this.properties = properties;
        this.processingVersion = processingVersion;
    }

    @Override
    @Transactional
    public void publish(EventMentionResolutionRequested event) {
        var classificationVersion = jdbcClient
                .sql("""
                        SELECT version FROM event_mention_classification_versions
                        WHERE mention_id = :mentionId AND current
                        """)
                .param("mentionId", event.mentionId())
                .query(Long.class)
                .optional()
                .orElse(1L);
        var versionedEvent = new EventMentionResolutionRequested(
                event.eventId(),
                event.correlationId(),
                event.timestamp(),
                EventMentionResolutionRequested.CURRENT_SCHEMA_VERSION,
                event.mentionId(),
                event.extractionRunId(),
                event.articleId(),
                processingVersion.value());
        jdbcClient
                .sql("""
                        INSERT INTO outbox_events (
                            event_id,
                            ingestion_run_id,
                            aggregate_type,
                            aggregate_id,
                            aggregate_version,
                            event_type,
                            topic,
                            partition_key,
                            correlation_id,
                            causation_id,
                            schema_version,
                            payload,
                            status,
                            attempt_count,
                            available_at,
                            created_at
                        )
                        VALUES (
                            :eventId,
                            NULL,
                            :aggregateType,
                            :aggregateId,
                            :aggregateVersion,
                            :eventType,
                            :topic,
                            :partitionKey,
                            :correlationId,
                            :causationId,
                            :schemaVersion,
                            CAST(:payload AS jsonb),
                            'PENDING',
                            0,
                            :createdAt,
                            :createdAt
                        )
                        """)
                .param("eventId", versionedEvent.eventId())
                .param("aggregateType", AGGREGATE_TYPE)
                .param("aggregateId", versionedEvent.mentionId())
                .param("aggregateVersion", classificationVersion)
                .param("eventType", EventMentionResolutionRequested.EVENT_TYPE)
                .param("topic", properties.topic())
                .param("partitionKey", versionedEvent.mentionId().toString())
                .param("correlationId", versionedEvent.correlationId())
                .param("causationId", null, Types.OTHER)
                .param("schemaVersion", versionedEvent.schemaVersion())
                .param("payload", objectMapper.valueToTree(versionedEvent).toString())
                .param("createdAt", versionedEvent.timestamp().atOffset(ZoneOffset.UTC))
                .update();
    }
}
