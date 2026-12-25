package dev.vlfors.chainnews.events.internal.adapter.persistence;

import dev.vlfors.chainnews.events.internal.application.port.EventReconciliationStore;
import dev.vlfors.chainnews.events.internal.application.reconciliation.EventMembershipReassignmentPage;
import dev.vlfors.chainnews.events.reconciliation.EventReconciliationCommand;
import dev.vlfors.chainnews.events.reconciliation.EventReconciliationOperations;
import dev.vlfors.chainnews.events.reconciliation.EventReconciliationProgress;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

@Repository
public class JdbcEventReconciliationStore implements EventReconciliationStore {
    private final JdbcClient jdbc;
    private final ObjectMapper json;

    public JdbcEventReconciliationStore(JdbcClient jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Override
    @Transactional
    public EventReconciliationOperations.SubmitOutcome submit(EventReconciliationCommand command) {
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended('event-reconciliation:' || :id, 0))")
                .param("id", command.operationId().toString())
                .query((row, number) -> Boolean.TRUE)
                .single();
        var current = jdbc.sql("""
                SELECT operation_version,operation_fingerprint FROM event_reconciliation_operations
                WHERE operation_id=:id FOR UPDATE
                """)
                .param("id", command.operationId())
                .query((row, number) -> new Current(
                        row.getLong("operation_version"),
                        row.getString("operation_fingerprint").strip()))
                .optional();
        if (current.isPresent() && current.orElseThrow().version() >= command.operationVersion()) {
            var value = current.orElseThrow();
            return value.version() == command.operationVersion()
                            && value.fingerprint().equals(command.operationFingerprint())
                    ? EventReconciliationOperations.SubmitOutcome.UNCHANGED
                    : EventReconciliationOperations.SubmitOutcome.STALE;
        }
        if (current.isEmpty() && command.operationVersion() != 1
                || current.isPresent()
                        && command.operationVersion() != current.orElseThrow().version() + 1) {
            throw new IllegalArgumentException("operation versions must be contiguous");
        }
        jdbc.sql("""
                INSERT INTO event_reconciliation_operation_versions(
                    operation_id,operation_version,kind,reason_code,policy_version,operation_fingerprint,
                    move_count,snapshot,created_at)
                VALUES (:id,:version,:kind,:reason,:policy,:fingerprint,:moveCount,CAST(:snapshot AS JSONB),:createdAt)
                """)
                .param("id", command.operationId())
                .param("version", command.operationVersion())
                .param("kind", command.kind().name())
                .param("reason", command.reasonCode())
                .param("policy", command.policyVersion())
                .param("fingerprint", command.operationFingerprint())
                .param("moveCount", command.moves().size())
                .param("snapshot", json.writeValueAsString(command))
                .param("createdAt", command.createdAt().atOffset(ZoneOffset.UTC))
                .update();
        for (var move : command.moves()) {
            jdbc.sql("""
                    INSERT INTO event_reconciliation_moves(
                        operation_id,operation_version,position,mention_id,from_event_id,to_event_id)
                    VALUES (:id,:version,:position,:mention,:fromEvent,:toEvent)
                    """)
                    .param("id", command.operationId())
                    .param("version", command.operationVersion())
                    .param("position", move.position())
                    .param("mention", move.mentionId())
                    .param("fromEvent", move.fromEventId())
                    .param("toEvent", move.toEventId())
                    .update();
        }
        jdbc.sql("""
                INSERT INTO event_reconciliation_operations(
                    operation_id,operation_version,kind,reason_code,policy_version,operation_fingerprint,
                    move_count,completed_moves,status,attempt_count,correlation_id,causation_id,updated_at)
                VALUES (:id,:version,:kind,:reason,:policy,:fingerprint,:moveCount,0,'PENDING',0,
                    :correlationId,:causationId,:updatedAt)
                ON CONFLICT (operation_id) DO UPDATE SET
                    operation_version=EXCLUDED.operation_version,kind=EXCLUDED.kind,
                    reason_code=EXCLUDED.reason_code,policy_version=EXCLUDED.policy_version,
                    operation_fingerprint=EXCLUDED.operation_fingerprint,move_count=EXCLUDED.move_count,
                    completed_moves=0,status='PENDING',attempt_count=0,last_error_code=NULL,
                    lock_token=NULL,locked_until=NULL,correlation_id=EXCLUDED.correlation_id,
                    causation_id=EXCLUDED.causation_id,updated_at=EXCLUDED.updated_at
                """)
                .param("id", command.operationId())
                .param("version", command.operationVersion())
                .param("kind", command.kind().name())
                .param("reason", command.reasonCode())
                .param("policy", command.policyVersion())
                .param("fingerprint", command.operationFingerprint())
                .param("moveCount", command.moves().size())
                .param("correlationId", command.correlationId())
                .param("causationId", command.causationId())
                .param("updatedAt", command.createdAt().atOffset(ZoneOffset.UTC))
                .update();
        return EventReconciliationOperations.SubmitOutcome.APPLIED;
    }

    @Override
    @Transactional
    public Optional<EventMembershipReassignmentPage> claim(
            UUID operationId, int pageSize, Instant now, Duration lease) {
        if (pageSize <= 0) throw new IllegalArgumentException("pageSize must be positive");
        if (lease.isZero() || lease.isNegative()) throw new IllegalArgumentException("lease must be positive");
        var token = UUID.randomUUID();
        var claimed = jdbc.sql("""
                UPDATE event_reconciliation_operations SET status='RUNNING',lock_token=:token,
                    locked_until=:lockedUntil,updated_at=:now
                WHERE operation_id=:id AND status<>'COMPLETED'
                  AND (status='PENDING' OR locked_until<=:now)
                RETURNING operation_version,reason_code,policy_version,completed_moves,
                          correlation_id,causation_id
                """)
                .param("token", token)
                .param("lockedUntil", now.plus(lease).atOffset(ZoneOffset.UTC))
                .param("now", now.atOffset(ZoneOffset.UTC))
                .param("id", operationId)
                .query((row, number) -> new Claimed(
                        row.getLong("operation_version"),
                        row.getString("reason_code"),
                        row.getString("policy_version"),
                        row.getInt("completed_moves"),
                        row.getObject("correlation_id", UUID.class),
                        row.getObject("causation_id", UUID.class)))
                .optional();
        if (claimed.isEmpty()) return Optional.empty();
        var value = claimed.orElseThrow();
        var moves = jdbc.sql("""
                SELECT position,mention_id,from_event_id,to_event_id FROM event_reconciliation_moves
                WHERE operation_id=:id AND operation_version=:version AND position>:completed
                ORDER BY position LIMIT :limit
                """)
                .param("id", operationId)
                .param("version", value.version())
                .param("completed", value.completedMoves())
                .param("limit", pageSize)
                .query((row, number) -> new EventReconciliationCommand.Move(
                        row.getInt("position"),
                        row.getObject("mention_id", UUID.class),
                        row.getObject("from_event_id", UUID.class),
                        row.getObject("to_event_id", UUID.class)))
                .list();
        if (moves.isEmpty()) throw new IllegalStateException("unfinished operation has no remaining moves");
        return Optional.of(new EventMembershipReassignmentPage(
                operationId,
                value.version(),
                token,
                value.reasonCode(),
                value.policyVersion(),
                moves,
                value.correlationId(),
                value.causationId()));
    }

    @Override
    @Transactional
    public EventReconciliationProgress complete(EventMembershipReassignmentPage page, Instant at) {
        var last = page.moves().getLast().position();
        var updated = jdbc.sql("""
                UPDATE event_reconciliation_operations SET completed_moves=:completed,
                    status=CASE WHEN :completed=move_count THEN 'COMPLETED' ELSE 'PENDING' END,
                    lock_token=NULL,locked_until=NULL,last_error_code=NULL,updated_at=:at
                WHERE operation_id=:id AND operation_version=:version AND status='RUNNING' AND lock_token=:token
                """)
                .param("completed", last)
                .param("at", at.atOffset(ZoneOffset.UTC))
                .param("id", page.operationId())
                .param("version", page.operationVersion())
                .param("token", page.leaseToken())
                .update();
        if (updated != 1) throw new IllegalStateException("event reconciliation page claim is stale");
        return progress(page.operationId()).orElseThrow();
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void failed(EventMembershipReassignmentPage page, String errorCode, Instant at) {
        var updated = jdbc.sql("""
                UPDATE event_reconciliation_operations SET status='PENDING',attempt_count=attempt_count+1,
                    last_error_code=:error,lock_token=NULL,locked_until=NULL,updated_at=:at
                WHERE operation_id=:id AND operation_version=:version AND lock_token=:token
                """)
                .param("error", safeError(errorCode))
                .param("at", at.atOffset(ZoneOffset.UTC))
                .param("id", page.operationId())
                .param("version", page.operationVersion())
                .param("token", page.leaseToken())
                .update();
        if (updated != 1) {
            var currentVersion = jdbc.sql("""
                    SELECT operation_version FROM event_reconciliation_operations WHERE operation_id=:id
                    """)
                    .param("id", page.operationId())
                    .query(Long.class)
                    .optional();
            if (currentVersion.isPresent() && currentVersion.orElseThrow() > page.operationVersion()) return;
            throw new IllegalStateException("event reconciliation page claim is stale");
        }
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<EventReconciliationProgress> progress(UUID operationId) {
        return jdbc.sql("""
                SELECT operation_version,status,completed_moves,move_count,attempt_count,last_error_code,updated_at
                FROM event_reconciliation_operations WHERE operation_id=:id
                """)
                .param("id", operationId)
                .query((row, number) -> new EventReconciliationProgress(
                        operationId,
                        row.getLong("operation_version"),
                        EventReconciliationProgress.Status.valueOf(row.getString("status")),
                        row.getInt("completed_moves"),
                        row.getInt("move_count"),
                        row.getInt("attempt_count"),
                        row.getString("last_error_code"),
                        row.getTimestamp("updated_at").toInstant()))
                .optional();
    }

    private static String safeError(String value) {
        if (value == null || value.isBlank()) return "UNCLASSIFIED";
        var normalized = value.strip();
        return normalized.length() <= 200 ? normalized : normalized.substring(0, 200);
    }

    private record Current(long version, String fingerprint) {}

    private record Claimed(
            long version,
            String reasonCode,
            String policyVersion,
            int completedMoves,
            UUID correlationId,
            UUID causationId) {}
}
