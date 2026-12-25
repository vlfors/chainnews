package dev.vlfors.chainnews.ingestion.internal.adapter.outbox;

import dev.vlfors.chainnews.ingestion.internal.application.event.NewsReceived;
import dev.vlfors.chainnews.ingestion.internal.application.port.DeadOutboxEventStore;
import dev.vlfors.chainnews.ingestion.internal.application.port.DomainEventPublisher;
import dev.vlfors.chainnews.ingestion.internal.application.port.OutboxRequeueResult;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.sql.Types;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

/**
 * PostgreSQL-backed transactional outbox for recording, claiming, retrying, and
 * completing {@link NewsReceived} events without coupling application code to Kafka.
 */
@Repository
class JdbcTransactionalOutbox implements DomainEventPublisher, DeadOutboxEventStore {

    private static final String ARTICLE_AGGREGATE = "ARTICLE";

    private final JdbcClient jdbcClient;
    private final ObjectMapper objectMapper;
    private final OutboxProperties properties;

    JdbcTransactionalOutbox(JdbcClient jdbcClient, ObjectMapper objectMapper, OutboxProperties properties) {
        this.jdbcClient = jdbcClient;
        this.objectMapper = objectMapper;
        this.properties = properties;
    }

    @Override
    @Transactional
    public void publish(NewsReceived event) {
        jdbcClient
                .sql("""
                        INSERT INTO outbox_events (
                            event_id,
                            ingestion_run_id,
                            aggregate_type,
                            aggregate_id,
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
                            :ingestionRunId,
                            :aggregateType,
                            :aggregateId,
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
                .param("eventId", event.eventId())
                .param("ingestionRunId", event.ingestionRunId())
                .param("aggregateType", ARTICLE_AGGREGATE)
                .param("aggregateId", event.articleId())
                .param("eventType", NewsReceived.EVENT_TYPE)
                .param("topic", properties.topic())
                .param("partitionKey", event.articleId().toString())
                .param("correlationId", event.correlationId())
                .param("causationId", event.causationId(), Types.OTHER)
                .param("schemaVersion", event.schemaVersion())
                .param("payload", serialize(event))
                .param("createdAt", event.timestamp().atOffset(ZoneOffset.UTC))
                .update();
    }

    @Transactional
    List<ClaimedOutboxEvent> claim(int batchSize, Instant now, Instant lockedUntil, UUID lockToken) {
        return jdbcClient
                .sql("""
                        WITH candidates AS (
                            SELECT event_id
                            FROM outbox_events
                            WHERE (
                                status = 'PENDING'
                                AND available_at <= :now
                            ) OR (
                                status = 'IN_PROGRESS'
                                AND locked_until <= :now
                            )
                            ORDER BY created_at, event_id
                            LIMIT :batchSize
                            FOR UPDATE SKIP LOCKED
                        )
                        UPDATE outbox_events AS event
                        SET status = 'IN_PROGRESS',
                            attempt_count = event.attempt_count + 1,
                            locked_until = :lockedUntil,
                            lock_token = :lockToken
                        FROM candidates
                        WHERE event.event_id = candidates.event_id
                        RETURNING
                            event.event_id,
                            event.correlation_id,
                            event.topic,
                            event.partition_key,
                            event.payload::text AS payload,
                            event.attempt_count,
                            event.lock_token,
                            COALESCE(event.last_requeued_at, event.created_at) AS queued_at
                        """)
                .param("now", now.atOffset(ZoneOffset.UTC))
                .param("lockedUntil", lockedUntil.atOffset(ZoneOffset.UTC))
                .param("lockToken", lockToken)
                .param("batchSize", batchSize)
                .query((resultSet, rowNumber) -> new ClaimedOutboxEvent(
                        resultSet.getObject("event_id", UUID.class),
                        resultSet.getObject("correlation_id", UUID.class),
                        resultSet.getString("topic"),
                        resultSet.getString("partition_key"),
                        resultSet.getString("payload"),
                        resultSet.getInt("attempt_count"),
                        resultSet.getObject("lock_token", UUID.class),
                        resultSet.getObject("queued_at", OffsetDateTime.class).toInstant()))
                .list();
    }

    @Transactional
    boolean renewLease(ClaimedOutboxEvent event, Instant lockedUntil) {
        return jdbcClient
                        .sql("""
                        UPDATE outbox_events
                        SET locked_until = :lockedUntil
                        WHERE event_id = :eventId
                          AND status = 'IN_PROGRESS'
                          AND lock_token = :lockToken
                        """)
                        .param("lockedUntil", lockedUntil.atOffset(ZoneOffset.UTC))
                        .param("eventId", event.eventId())
                        .param("lockToken", event.lockToken())
                        .update()
                == 1;
    }

    long countPending() {
        return jdbcClient
                .sql("SELECT COUNT(*) FROM outbox_events WHERE status = 'PENDING'")
                .query(Long.class)
                .single();
    }

    @Override
    @Transactional
    public OutboxRequeueResult requeue(UUID eventId, Instant requeuedAt) {
        var status = jdbcClient
                .sql("""
                        SELECT status
                        FROM outbox_events
                        WHERE event_id = :eventId
                        FOR UPDATE
                        """)
                .param("eventId", eventId)
                .query(String.class)
                .optional();
        if (status.isEmpty()) {
            return OutboxRequeueResult.NOT_FOUND;
        }
        if (!"DEAD".equals(status.get())) {
            return OutboxRequeueResult.NOT_DEAD;
        }
        var updated = jdbcClient
                .sql("""
                        UPDATE outbox_events
                        SET status = 'PENDING',
                            attempt_count = 0,
                            available_at = :requeuedAt,
                            locked_until = NULL,
                            lock_token = NULL,
                            published_at = NULL,
                            requeue_count = requeue_count + 1,
                            last_requeued_at = :requeuedAt
                        WHERE event_id = :eventId
                          AND status = 'DEAD'
                        """)
                .param("eventId", eventId)
                .param("requeuedAt", requeuedAt.atOffset(ZoneOffset.UTC))
                .update();
        return updated == 1 ? OutboxRequeueResult.REQUEUED : OutboxRequeueResult.NOT_DEAD;
    }

    @Transactional
    boolean markPublished(ClaimedOutboxEvent event, Instant publishedAt) {
        return jdbcClient
                        .sql("""
                        UPDATE outbox_events
                        SET status = 'PUBLISHED',
                            published_at = :publishedAt,
                            locked_until = NULL,
                            lock_token = NULL,
                            last_error = NULL
                        WHERE event_id = :eventId
                          AND status = 'IN_PROGRESS'
                          AND lock_token = :lockToken
                        """)
                        .param("publishedAt", publishedAt.atOffset(ZoneOffset.UTC))
                        .param("eventId", event.eventId())
                        .param("lockToken", event.lockToken())
                        .update()
                == 1;
    }

    @Transactional
    boolean markFailed(ClaimedOutboxEvent event, Instant availableAt, String error, boolean dead) {
        return jdbcClient
                        .sql("""
                        UPDATE outbox_events
                        SET status = :status,
                            available_at = :availableAt,
                            locked_until = NULL,
                            lock_token = NULL,
                            last_error = :lastError
                        WHERE event_id = :eventId
                          AND status = 'IN_PROGRESS'
                          AND lock_token = :lockToken
                        """)
                        .param("status", dead ? "DEAD" : "PENDING")
                        .param("availableAt", availableAt.atOffset(ZoneOffset.UTC))
                        .param("lastError", limit(error, 4000))
                        .param("eventId", event.eventId())
                        .param("lockToken", event.lockToken())
                        .update()
                == 1;
    }

    private String serialize(NewsReceived event) {
        var payload = objectMapper.createObjectNode();
        payload.put("eventType", NewsReceived.EVENT_TYPE);
        payload.put("eventId", event.eventId().toString());
        payload.put("correlationId", event.correlationId().toString());
        if (event.causationId() == null) {
            payload.putNull("causationId");
        } else {
            payload.put("causationId", event.causationId().toString());
        }
        payload.put("timestamp", event.timestamp().toString());
        payload.put("schemaVersion", event.schemaVersion());
        payload.put("ingestionRunId", event.ingestionRunId().toString());
        payload.put("articleId", event.articleId().toString());
        return objectMapper.writeValueAsString(payload);
    }

    private String limit(String value, int maxLength) {
        if (value == null || value.length() <= maxLength) {
            return value;
        }
        return value.substring(0, maxLength);
    }
}
