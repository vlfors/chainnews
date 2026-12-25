package dev.vlfors.chainnews.events.internal.adapter.messaging;

import dev.vlfors.chainnews.events.internal.application.event.EventMentionResolutionRequested;
import dev.vlfors.chainnews.events.internal.application.extraction.EventMentionProgressionPolicy;
import dev.vlfors.chainnews.events.internal.application.port.EventResolutionWriter;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

/**
 * Enqueues a bounded batch of mentions without a resolution for the current
 * processing version, skipping mentions the current progression policy
 * retains, mentions of extraction runs replaced by a re-extraction, and
 * mentions that already have a request for this version.
 */
public class JdbcEventMentionReprocessor {

    private static final String AGGREGATE_TYPE = "EVENT_MENTION";
    private static final String EVENT_TYPE_PREFIX = "event-mention.reprocessing-requested.";

    private final JdbcClient jdbcClient;
    private final ObjectMapper objectMapper;
    private final EventResolutionMessagingProperties messaging;
    private final EventReprocessingProperties properties;
    private final EventResolutionProcessingVersion processingVersion;
    private final Clock clock;
    private final EventResolutionWriter resolutionWriter;

    JdbcEventMentionReprocessor(
            JdbcClient jdbcClient,
            ObjectMapper objectMapper,
            EventResolutionMessagingProperties messaging,
            EventReprocessingProperties properties,
            EventResolutionProcessingVersion processingVersion,
            Clock clock,
            EventResolutionWriter resolutionWriter) {
        this.jdbcClient = jdbcClient;
        this.objectMapper = objectMapper;
        this.messaging = messaging;
        this.properties = properties;
        this.processingVersion = processingVersion;
        this.clock = clock;
        this.resolutionWriter = resolutionWriter;
    }

    @Scheduled(
            fixedDelayString = "${chainnews.events.resolution.reprocessing.poll-interval:1m}",
            initialDelayString = "${chainnews.events.resolution.reprocessing.initial-delay:30s}")
    @Transactional
    public int enqueueStaleMentions() {
        // Replaced runs first: their mentions leave their Events before current mentions are resolved.
        resolutionWriter.detachSupersededMentions(properties.batchSize(), UUID.randomUUID());
        var eventType = EVENT_TYPE_PREFIX
                + UUID.nameUUIDFromBytes(processingVersion.value().getBytes(StandardCharsets.UTF_8));
        var rows = jdbcClient
                .sql("""
                        SELECT mention.id AS mention_id,
                               mention.extraction_run_id,
                               run.article_id
                        FROM event_mentions mention
                        JOIN event_extraction_runs run
                          ON run.id = mention.extraction_run_id
                        WHERE NOT EXISTS (
                            SELECT 1
                            FROM event_resolution_decisions current
                            WHERE current.mention_id = mention.id
                              AND current.processing_version = :processingVersion
                        )
                          AND NOT EXISTS (
                            SELECT 1
                            FROM event_mention_progression_decisions retained
                            WHERE retained.mention_id = mention.id
                              AND retained.policy_version = :progressionVersion
                              AND retained.disposition = 'RETAIN_ONLY'
                        )
                          AND NOT EXISTS (
                            SELECT 1
                            FROM event_extraction_run_supersessions superseded
                            WHERE superseded.superseded_run_id
                                = mention.extraction_run_id
                        )
                          AND NOT EXISTS (
                            SELECT 1
                            FROM outbox_events queued
                            WHERE queued.aggregate_type = :aggregateType
                              AND queued.aggregate_id = mention.id
                              AND (
                                  queued.event_type = :eventType
                                  OR queued.payload ->> 'processingVersion'
                                      = :processingVersion
                              )
                        )
                        ORDER BY mention.created_at, mention.id
                        LIMIT :batchSize
                        FOR UPDATE OF mention SKIP LOCKED
                        """)
                .param("processingVersion", processingVersion.value())
                .param("progressionVersion", EventMentionProgressionPolicy.VERSION)
                .param("aggregateType", AGGREGATE_TYPE)
                .param("eventType", eventType)
                .param("batchSize", properties.batchSize())
                .query((row, rowNumber) -> new StaleMention(
                        row.getObject("mention_id", UUID.class),
                        row.getObject("extraction_run_id", UUID.class),
                        row.getObject("article_id", UUID.class)))
                .list();
        var now = clock.instant();
        for (var row : rows) {
            enqueue(row, eventType, now);
        }
        // Each attempt needs its own event_type: outbox uniqueness is
        // (aggregate_type, aggregate_id, event_type), so a published attempt
        // would otherwise block every later retry of the same mention.
        var due = jdbcClient
                .sql("""
                        SELECT mention.id AS mention_id,
                               mention.extraction_run_id,
                               run.article_id,
                               retry.attempt_count
                        FROM event_resolution_retrieval_retries retry
                        JOIN event_mentions mention
                          ON mention.id = retry.mention_id
                        JOIN event_extraction_runs run
                          ON run.id = mention.extraction_run_id
                        WHERE retry.status = 'PENDING'
                          AND retry.next_attempt_at <= :now
                          AND NOT EXISTS (
                            SELECT 1
                            FROM outbox_events queued
                            WHERE queued.aggregate_type = :aggregateType
                              AND queued.aggregate_id = mention.id
                              AND queued.event_type =
                                  :eventType || '.' || retry.attempt_count::text
                        )
                        ORDER BY retry.next_attempt_at, mention.id
                        LIMIT :batchSize
                        FOR UPDATE OF retry SKIP LOCKED
                        """)
                .param("now", now.atOffset(ZoneOffset.UTC))
                .param("aggregateType", AGGREGATE_TYPE)
                .param("eventType", eventType)
                .param("batchSize", properties.batchSize())
                .query((row, rowNumber) -> new DueRetry(
                        new StaleMention(
                                row.getObject("mention_id", UUID.class),
                                row.getObject("extraction_run_id", UUID.class),
                                row.getObject("article_id", UUID.class)),
                        row.getInt("attempt_count")))
                .list();
        for (var row : due) {
            enqueue(row.mention(), eventType + "." + row.attemptCount(), now);
        }
        return rows.size() + due.size();
    }

    private void enqueue(StaleMention row, String eventType, Instant now) {
        var request = new EventMentionResolutionRequested(
                UUID.randomUUID(),
                row.extractionRunId(),
                now,
                EventMentionResolutionRequested.CURRENT_SCHEMA_VERSION,
                row.mentionId(),
                row.extractionRunId(),
                row.articleId(),
                processingVersion.value());
        jdbcClient
                .sql("""
                        INSERT INTO outbox_events (
                            event_id, ingestion_run_id, aggregate_type,
                            aggregate_id, event_type, topic, partition_key,
                            correlation_id, causation_id, schema_version,
                            payload, status, attempt_count, available_at,
                            created_at
                        ) VALUES (
                            :eventId, NULL, :aggregateType, :aggregateId,
                            :eventType, :topic, :partitionKey,
                            :correlationId, NULL, :schemaVersion,
                            CAST(:payload AS JSONB), 'PENDING', 0, :now, :now
                        )
                        ON CONFLICT DO NOTHING
                        """)
                .param("eventId", request.eventId())
                .param("aggregateType", AGGREGATE_TYPE)
                .param("aggregateId", request.mentionId())
                .param("eventType", eventType)
                .param("topic", messaging.topic())
                .param("partitionKey", request.mentionId().toString())
                .param("correlationId", request.correlationId())
                .param("schemaVersion", request.schemaVersion())
                .param("payload", objectMapper.valueToTree(request).toString())
                .param("now", now.atOffset(ZoneOffset.UTC))
                .update();
    }

    private record StaleMention(UUID mentionId, UUID extractionRunId, UUID articleId) {}

    private record DueRetry(StaleMention mention, int attemptCount) {}
}
