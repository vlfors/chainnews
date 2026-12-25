package dev.vlfors.chainnews.events.internal.adapter.messaging;

import dev.vlfors.chainnews.events.internal.application.event.CanonicalEventChanged;
import dev.vlfors.chainnews.events.internal.application.port.CanonicalEventChangePublisher;
import dev.vlfors.chainnews.events.candidatefacts.CanonicalEventFactsChanged;
import dev.vlfors.chainnews.events.graphprojection.EventGraphSnapshotChanged;
import dev.vlfors.chainnews.events.graphprojection.EventGraphSnapshotReader;
import dev.vlfors.chainnews.events.internal.adapter.persistence.CanonicalEventFactsView;
import dev.vlfors.chainnews.events.internal.adapter.persistence.JdbcEventGraphSnapshotHistory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.ObjectMapper;

import java.time.ZoneOffset;
import java.util.UUID;

/** Writes the public canonical Event change contract to the shared outbox. */
@Repository
class JdbcCanonicalEventChangedOutbox implements CanonicalEventChangePublisher {

    static final String AGGREGATE_TYPE = "CANONICAL_EVENT";
    static final String TOPIC = "canonical-event.changed.v1";

    private final JdbcClient jdbcClient;
    private final ObjectMapper objectMapper;
    private final CanonicalEventFactsView candidateFactsView;
    private final EventGraphSnapshotReader graphSnapshotReader;
    private final JdbcEventGraphSnapshotHistory graphSnapshotHistory;

    JdbcCanonicalEventChangedOutbox(
            JdbcClient jdbcClient,
            ObjectMapper objectMapper,
            CanonicalEventFactsView candidateFactsView,
            EventGraphSnapshotReader graphSnapshotReader,
            JdbcEventGraphSnapshotHistory graphSnapshotHistory) {
        this.jdbcClient = jdbcClient;
        this.objectMapper = objectMapper;
        this.candidateFactsView = candidateFactsView;
        this.graphSnapshotReader = graphSnapshotReader;
        this.graphSnapshotHistory = graphSnapshotHistory;
    }

    @Override
    public void publish(CanonicalEventChanged event) {
        jdbcClient
                .sql("""
                        INSERT INTO outbox_events (
                            event_id,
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
                            :messageId,
                            :aggregateType,
                            :eventId,
                            :membershipVersion,
                            :eventType,
                            :topic,
                            :partitionKey,
                            :correlationId,
                            :causationId,
                            :schemaVersion,
                            CAST(:payload AS JSONB),
                            'PENDING',
                            0,
                            :createdAt,
                            :createdAt
                        )
                        """)
                .param("messageId", event.messageId())
                .param("aggregateType", AGGREGATE_TYPE)
                .param("eventId", event.eventId())
                .param("membershipVersion", event.membershipVersion())
                .param("eventType", CanonicalEventChanged.EVENT_TYPE)
                .param("topic", TOPIC)
                .param("partitionKey", event.eventId().toString())
                .param("correlationId", event.correlationId())
                .param("causationId", event.causationId())
                .param("schemaVersion", event.schemaVersion())
                .param("payload", objectMapper.writeValueAsString(event))
                .param("createdAt", event.timestamp().atOffset(ZoneOffset.UTC))
                .update();
        publishCandidateFacts(event);
    }

    @Override
    public void publishCandidateFacts(CanonicalEventChanged change) {
        var facts = candidateFactsView
                .findVersioned(change.eventId())
                .orElseThrow(() -> new IllegalStateException("canonical Event facts missing: " + change.eventId()));
        var message = new CanonicalEventFactsChanged(
                UUID.randomUUID(),
                facts,
                change.correlationId(),
                change.causationId(),
                change.timestamp(),
                CanonicalEventFactsChanged.CURRENT_SCHEMA_VERSION);
        jdbcClient
                .sql("""
                INSERT INTO outbox_events (
                    event_id, aggregate_type, aggregate_id, aggregate_version,
                    event_type, topic, partition_key, correlation_id, causation_id,
                    schema_version, payload, status, attempt_count, available_at, created_at
                ) VALUES (
                    :messageId, :aggregateType, :eventId, :snapshotVersion,
                    :eventType, :topic, :partitionKey, :correlationId, :causationId,
                    :schemaVersion, CAST(:payload AS JSONB), 'PENDING', 0, :createdAt, :createdAt
                )
                """)
                .param("messageId", message.messageId())
                .param("aggregateType", AGGREGATE_TYPE)
                .param("eventId", facts.eventId())
                .param("snapshotVersion", facts.snapshotVersion())
                .param("eventType", CanonicalEventFactsChanged.EVENT_TYPE)
                .param("topic", "canonical-event.changed.v2")
                .param("partitionKey", facts.eventId().toString())
                .param("correlationId", message.correlationId())
                .param("causationId", message.causationId())
                .param("schemaVersion", message.schemaVersion())
                .param("payload", objectMapper.writeValueAsString(message))
                .param("createdAt", message.occurredAt().atOffset(ZoneOffset.UTC))
                .update();
        publishGraphSnapshot(change);
    }

    private void publishGraphSnapshot(CanonicalEventChanged change) {
        var snapshot = graphSnapshotReader
                .findLatest(change.eventId())
                .orElseThrow(() -> new IllegalStateException("Event graph snapshot missing: " + change.eventId()));
        graphSnapshotHistory.record(snapshot);
        var message = new EventGraphSnapshotChanged(
                UUID.randomUUID(),
                1,
                change.eventId(),
                snapshot.snapshotVersion(),
                snapshot.event().eventFactsVersion(),
                snapshot.event().membershipVersion(),
                snapshot.snapshotFingerprint(),
                EventGraphSnapshotChanged.ChangeKind.UPSERT,
                change.correlationId(),
                change.causationId(),
                change.timestamp());
        jdbcClient
                .sql("""
                INSERT INTO outbox_events (
                    event_id, aggregate_type, aggregate_id, aggregate_version, event_type, topic, partition_key,
                    correlation_id, causation_id, schema_version, payload, status, attempt_count, available_at, created_at
                ) VALUES (
                    :messageId, 'EVENT_GRAPH_SNAPSHOT', :eventId, :snapshotVersion, :eventType, :topic, :partitionKey,
                    :correlationId, :causationId, 1, CAST(:payload AS JSONB), 'PENDING', 0, :createdAt, :createdAt
                )
                ON CONFLICT (aggregate_type, aggregate_id, event_type, aggregate_version) DO NOTHING
                """)
                .param("messageId", message.messageId())
                .param("eventId", message.eventId())
                .param("snapshotVersion", message.snapshotVersion())
                .param("eventType", EventGraphSnapshotChanged.EVENT_TYPE)
                .param("topic", EventGraphSnapshotChanged.TOPIC)
                .param("partitionKey", message.eventId().toString())
                .param("correlationId", message.correlationId())
                .param("causationId", message.causationId())
                .param("payload", objectMapper.writeValueAsString(message))
                .param("createdAt", message.occurredAt().atOffset(ZoneOffset.UTC))
                .update();
    }
}
