package dev.vlfors.chainnews.graph.internal.adapter.persistence;

import dev.vlfors.chainnews.graph.internal.application.port.ProjectionInboxStore;
import dev.vlfors.chainnews.graph.internal.application.projection.GraphProjectionContractException;
import dev.vlfors.chainnews.graph.internal.application.projection.GraphProjectionNotReadyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;

/** PostgreSQL delivery deduplication and aggregate version fence. */
@Repository
public class JdbcProjectionInboxStore implements ProjectionInboxStore {
    private final JdbcClient jdbc;

    public JdbcProjectionInboxStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    @Transactional
    public Receipt receive(
            UUID messageId,
            String aggregateType,
            UUID aggregateId,
            long version,
            String fingerprint,
            Instant receivedAt) {
        var readiness = jdbc.sql("SELECT readiness FROM graph_projection_state WHERE singleton")
                .query(String.class)
                .single();
        if (!"READY".equals(readiness) && !"REPLAYING".equals(readiness)) {
            throw new GraphProjectionNotReadyException(readiness);
        }
        var inserted = jdbc.sql("""
                INSERT INTO graph_projection_inbox(message_id, aggregate_type, aggregate_id, aggregate_version,
                    fingerprint, status, received_at)
                VALUES (:messageId, :type, :id, :version, :fingerprint, 'RECEIVED', :at)
                ON CONFLICT (message_id) DO NOTHING
                """)
                .param("messageId", messageId)
                .param("type", aggregateType)
                .param("id", aggregateId)
                .param("version", version)
                .param("fingerprint", fingerprint)
                .param("at", receivedAt.atOffset(ZoneOffset.UTC))
                .update();
        var receipt = jdbc.sql("""
                SELECT aggregate_type, aggregate_id, aggregate_version, fingerprint, status
                FROM graph_projection_inbox WHERE message_id=:messageId FOR UPDATE
                """)
                .param("messageId", messageId)
                .query((row, n) -> new StoredReceipt(
                        row.getString("aggregate_type"),
                        row.getObject("aggregate_id", UUID.class),
                        row.getLong("aggregate_version"),
                        row.getString("fingerprint"),
                        row.getString("status")))
                .single();
        if (!receipt.matches(aggregateType, aggregateId, version, fingerprint)) {
            return Receipt.REJECTED;
        }
        if ("COMPLETED".equals(receipt.status())) return Receipt.COMPLETED;
        var aggregate = jdbc.sql("""
                SELECT latest_version, latest_fingerprint FROM graph_projection_aggregates
                WHERE aggregate_type=:type AND aggregate_id=:id
                """)
                .param("type", aggregateType)
                .param("id", aggregateId)
                .query((row, n) -> new Aggregate(row.getLong("latest_version"), row.getString("latest_fingerprint")))
                .optional();
        if (aggregate.isPresent()) {
            var current = aggregate.orElseThrow();
            if (current.version() > version
                    || current.version() == version && current.fingerprint().equals(fingerprint)) {
                jdbc.sql("""
                        UPDATE graph_projection_inbox SET status='COMPLETED', outcome=:outcome, completed_at=:at
                        WHERE message_id=:messageId
                        """)
                        .param("outcome", current.version() > version ? "STALE" : "DUPLICATE")
                        .param("at", receivedAt.atOffset(ZoneOffset.UTC))
                        .param("messageId", messageId)
                        .update();
                return Receipt.COMPLETED;
            }
            if (current.version() == version) {
                jdbc.sql("""
                        UPDATE graph_projection_inbox SET status='FAILED', last_error_code='VERSION_CONFLICT'
                        WHERE message_id=:messageId
                        """).param("messageId", messageId).update();
                jdbc.sql("""
                        INSERT INTO graph_projection_failures(message_id, error_code, retryable, failed_at)
                        VALUES (:messageId, 'VERSION_CONFLICT', FALSE, :at)
                        """)
                        .param("messageId", messageId)
                        .param("at", receivedAt.atOffset(ZoneOffset.UTC))
                        .update();
                return Receipt.REJECTED;
            }
        }
        if (inserted == 0) {
            jdbc.sql(
                            "UPDATE graph_projection_inbox SET status='RECEIVED', attempt_count=attempt_count+1 WHERE message_id=:id")
                    .param("id", messageId)
                    .update();
            return Receipt.RETRY;
        }
        return Receipt.NEW;
    }

    @Override
    @Transactional
    public void complete(UUID messageId, String outcome, Instant completedAt) {
        var receipt = jdbc.sql("""
                SELECT aggregate_type, aggregate_id, aggregate_version, fingerprint
                FROM graph_projection_inbox WHERE message_id=:id FOR UPDATE
                """)
                .param("id", messageId)
                .query((row, n) -> new StoredReceipt(
                        row.getString("aggregate_type"),
                        row.getObject("aggregate_id", UUID.class),
                        row.getLong("aggregate_version"),
                        row.getString("fingerprint"),
                        "RECEIVED"))
                .single();
        jdbc.sql("""
                INSERT INTO graph_projection_aggregates(aggregate_type, aggregate_id, latest_version,
                    latest_fingerprint, projection_status, updated_at)
                VALUES (:type, :id, :version, :fingerprint, :outcome, :at)
                ON CONFLICT (aggregate_type, aggregate_id) DO UPDATE
                SET latest_version=EXCLUDED.latest_version, latest_fingerprint=EXCLUDED.latest_fingerprint,
                    projection_status=EXCLUDED.projection_status, updated_at=EXCLUDED.updated_at
                WHERE graph_projection_aggregates.latest_version < EXCLUDED.latest_version
                   OR (graph_projection_aggregates.latest_version = EXCLUDED.latest_version
                       AND graph_projection_aggregates.latest_fingerprint = EXCLUDED.latest_fingerprint)
                """)
                .param("type", receipt.type())
                .param("id", receipt.id())
                .param("version", receipt.version())
                .param("fingerprint", receipt.fingerprint())
                .param("outcome", outcome)
                .param("at", completedAt.atOffset(ZoneOffset.UTC))
                .update();
        jdbc.sql("""
                UPDATE graph_projection_inbox SET status='COMPLETED', outcome=:outcome, completed_at=:at,
                    last_error_code=NULL WHERE message_id=:id
                """)
                .param("outcome", outcome)
                .param("at", completedAt.atOffset(ZoneOffset.UTC))
                .param("id", messageId)
                .update();
        jdbc.sql("""
                UPDATE graph_projection_state SET last_success_at=:at, updated_at=:at WHERE singleton
                """).param("at", completedAt.atOffset(ZoneOffset.UTC)).update();
    }

    @Override
    @Transactional
    public void fail(UUID messageId, String errorCode, boolean retryable, Instant failedAt) {
        jdbc.sql("""
                UPDATE graph_projection_inbox SET status=:status, last_error_code=:code WHERE message_id=:id
                """)
                .param("status", retryable ? "RETRY" : "FAILED")
                .param("code", errorCode)
                .param("id", messageId)
                .update();
        jdbc.sql("""
                INSERT INTO graph_projection_failures(message_id, error_code, retryable, failed_at)
                VALUES (:id, :code, :retryable, :at)
                """)
                .param("id", messageId)
                .param("code", errorCode)
                .param("retryable", retryable)
                .param("at", failedAt.atOffset(ZoneOffset.UTC))
                .update();
    }

    @Override
    @Transactional
    public void deadLettered(UUID messageId) {
        jdbc.sql("""
                UPDATE graph_projection_inbox SET status='FAILED', last_error_code='DEAD_LETTERED'
                WHERE message_id=:id AND status IN ('RECEIVED','RETRY')
                """).param("id", messageId).update();
    }

    private record Aggregate(long version, String fingerprint) {}

    private record StoredReceipt(String type, UUID id, long version, String fingerprint, String status) {
        boolean matches(String expectedType, UUID expectedId, long expectedVersion, String expectedFingerprint) {
            return type.equals(expectedType)
                    && id.equals(expectedId)
                    && version == expectedVersion
                    && fingerprint.equals(expectedFingerprint);
        }
    }
}
