package dev.vlfors.chainnews.events.internal.adapter.messaging;

import dev.vlfors.chainnews.events.internal.application.port.EventExtractor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;

/**
 * Enqueues a bounded batch of articles whose latest extraction run left a
 * mention without required identities and that have no run for the current
 * extraction fingerprint yet.
 *
 * <p>The outbox key {@code (aggregate_type, aggregate_id, event_type)} embeds
 * the fingerprint, so each article is queued at most once per fingerprint.</p>
 */
public class JdbcArticleReextractionScanner {

    private static final String MISSING_REQUIRED_IDENTITIES = "MISSING_REQUIRED_IDENTITIES";

    private final JdbcClient jdbcClient;
    private final ObjectMapper objectMapper;
    private final EventExtractionReprocessingProperties properties;
    private final EventExtractor extractor;
    private final Clock clock;

    JdbcArticleReextractionScanner(
            JdbcClient jdbcClient,
            ObjectMapper objectMapper,
            EventExtractionReprocessingProperties properties,
            EventExtractor extractor,
            Clock clock) {
        this.jdbcClient = jdbcClient;
        this.objectMapper = objectMapper;
        this.properties = properties;
        this.extractor = extractor;
        this.clock = clock;
    }

    @Scheduled(
            fixedDelayString = "${chainnews.events.extraction.reprocessing.poll-interval:1m}",
            initialDelayString = "${chainnews.events.extraction.reprocessing.initial-delay:30s}")
    @Transactional
    public int enqueueIncompleteArticles() {
        var fingerprint = ExtractionFingerprint.current(extractor.metadata());
        var eventType = ArticleReextractionRequestedMessage.eventType(fingerprint);
        var rows = jdbcClient
                .sql("""
                        SELECT run.id AS run_id,
                               run.article_id
                        FROM event_extraction_runs run
                        WHERE NOT EXISTS (
                            SELECT 1
                            FROM event_extraction_runs newer
                            WHERE newer.article_id = run.article_id
                              AND (newer.created_at, newer.id)
                                  > (run.created_at, run.id)
                        )
                          AND NOT EXISTS (
                            SELECT 1
                            FROM event_extraction_runs current
                            WHERE current.article_id = run.article_id
                              AND current.segmenter_version = :segmenterVersion
                              AND current.extractor_version = :extractorVersion
                              AND current.prompt_version = :promptVersion
                              AND current.schema_version = :schemaVersion
                              AND current.model = :model
                        )
                          AND EXISTS (
                            SELECT 1
                            FROM event_mentions mention
                            JOIN LATERAL (
                                SELECT decision.reason
                                FROM event_resolution_decisions decision
                                WHERE decision.mention_id = mention.id
                                ORDER BY decision.created_at DESC, decision.id DESC
                                LIMIT 1
                            ) latest ON TRUE
                            WHERE mention.extraction_run_id = run.id
                              AND latest.reason = :reason
                        )
                          AND NOT EXISTS (
                            SELECT 1
                            FROM outbox_events queued
                            WHERE queued.aggregate_type = :aggregateType
                              AND queued.aggregate_id = run.article_id
                              AND queued.event_type = :eventType
                        )
                        ORDER BY run.created_at, run.id
                        LIMIT :batchSize
                        FOR UPDATE OF run SKIP LOCKED
                        """)
                .param("segmenterVersion", fingerprint.segmenterVersion())
                .param("extractorVersion", fingerprint.extractorVersion())
                .param("promptVersion", fingerprint.promptVersion())
                .param("schemaVersion", fingerprint.schemaVersion())
                .param("model", fingerprint.model())
                .param("reason", MISSING_REQUIRED_IDENTITIES)
                .param("aggregateType", ArticleReextractionRequestedMessage.AGGREGATE_TYPE)
                .param("eventType", eventType)
                .param("batchSize", properties.batchSize())
                .query((row, rowNumber) ->
                        new IncompleteRun(row.getObject("run_id", UUID.class), row.getObject("article_id", UUID.class)))
                .list();
        var now = clock.instant();
        var queued = 0;
        for (var row : rows) {
            queued += enqueue(
                    jdbcClient, objectMapper, properties.topic(), fingerprint, row.runId(), row.articleId(), now);
        }
        return queued;
    }

    /**
     * Queues one re-extraction of {@code articleId} superseding {@code runId}. Returns 0 when the
     * article is already queued for this fingerprint: the outbox key embeds the fingerprint.
     */
    static int enqueue(
            JdbcClient jdbcClient,
            ObjectMapper objectMapper,
            String topic,
            ExtractionFingerprint fingerprint,
            UUID runId,
            UUID articleId,
            Instant now) {
        var eventType = ArticleReextractionRequestedMessage.eventType(fingerprint);
        var request = new ArticleReextractionRequestedMessage(
                UUID.randomUUID(),
                runId,
                runId,
                now,
                ArticleReextractionRequestedMessage.CURRENT_SCHEMA_VERSION,
                articleId,
                runId,
                fingerprint.id());
        return jdbcClient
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
                                :correlationId, :causationId, :schemaVersion,
                                CAST(:payload AS JSONB), 'PENDING', 0, :now, :now
                            )
                            ON CONFLICT DO NOTHING
                            """)
                .param("eventId", request.eventId())
                .param("aggregateType", ArticleReextractionRequestedMessage.AGGREGATE_TYPE)
                .param("aggregateId", request.articleId())
                .param("eventType", eventType)
                .param("topic", topic)
                .param("partitionKey", request.articleId().toString())
                .param("correlationId", request.correlationId())
                .param("causationId", request.causationId())
                .param("schemaVersion", request.schemaVersion())
                .param("payload", objectMapper.valueToTree(request).toString())
                .param("now", now.atOffset(ZoneOffset.UTC))
                .update();
    }

    private record IncompleteRun(UUID runId, UUID articleId) {}
}
