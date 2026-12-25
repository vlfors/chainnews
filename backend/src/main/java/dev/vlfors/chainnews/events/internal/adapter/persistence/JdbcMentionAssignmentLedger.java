package dev.vlfors.chainnews.events.internal.adapter.persistence;

import dev.vlfors.chainnews.events.assignments.EventAssignmentState;
import dev.vlfors.chainnews.events.assignments.EventMentionAssignment;
import dev.vlfors.chainnews.events.assignments.EventMentionAssignmentChanged;
import dev.vlfors.chainnews.events.internal.application.assignment.MentionAssignmentChange;
import dev.vlfors.chainnews.events.internal.application.port.MentionAssignmentLedger;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Types;
import java.time.Clock;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.Optional;
import java.util.TreeSet;
import java.util.UUID;

@Repository
class JdbcMentionAssignmentLedger implements MentionAssignmentLedger {
    private static final String AGGREGATE_TYPE = "EVENT_MENTION_ASSIGNMENT";
    private final JdbcClient jdbc;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    JdbcMentionAssignmentLedger(JdbcClient jdbc, ObjectMapper objectMapper, Clock clock) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
        this.clock = clock;
    }

    @Override
    @Transactional
    public Result record(MentionAssignmentChange change) {
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended('mention-assignment-v3:' || :id, 0))")
                .param("id", change.mentionId().toString())
                .query((row, number) -> Boolean.TRUE)
                .single();
        var current = current(change.mentionId());
        var fingerprint = hash(change.state().name() + "|"
                + change.eventId().map(UUID::toString).orElse("-") + "|" + change.policyVersion());
        if (current.isPresent()
                && current.orElseThrow().assignment().materialFingerprint().equals(fingerprint)) {
            return new Result(current.orElseThrow().assignment(), false);
        }
        var affectedEvents = new TreeSet<UUID>();
        current.flatMap(value -> value.assignment().eventId()).ifPresent(affectedEvents::add);
        change.eventId().ifPresent(affectedEvents::add);
        lockDossierEvents(affectedEvents);
        current.ifPresent(value -> jdbc.sql("""
                        UPDATE event_mention_assignment_versions SET current = FALSE
                        WHERE mention_id = :mentionId AND assignment_version = :version AND current
                        """)
                .param("mentionId", change.mentionId())
                .param("version", value.assignment().assignmentVersion())
                .update());
        var next =
                current.map(value -> value.assignment().assignmentVersion() + 1).orElse(1L);
        var now = clock.instant();
        jdbc.sql("""
                        INSERT INTO event_mention_assignment_versions (
                            mention_id, assignment_version, state, event_id, reason_code, policy_version,
                            material_fingerprint, supersedes_version, current, created_at
                        ) VALUES (
                            :mentionId, :version, :state, :eventId, :reason, :policy,
                            :fingerprint, :supersedes, TRUE, :createdAt
                        )
                        """)
                .param("mentionId", change.mentionId())
                .param("version", next)
                .param("state", change.state().name())
                .param("eventId", change.eventId().orElse(null), Types.OTHER)
                .param("reason", change.reasonCode())
                .param("policy", change.policyVersion())
                .param("fingerprint", fingerprint)
                .param(
                        "supersedes",
                        current.map(value -> value.assignment().assignmentVersion())
                                .orElse(null),
                        Types.BIGINT)
                .param("createdAt", now.atOffset(ZoneOffset.UTC))
                .update();
        var assignment = new EventMentionAssignment(
                change.mentionId(),
                next,
                change.state(),
                change.eventId(),
                change.reasonCode(),
                change.policyVersion(),
                fingerprint,
                now);
        publish(change, current.flatMap(value -> value.assignment().eventId()), assignment);
        return new Result(assignment, true);
    }

    private void lockDossierEvents(Iterable<UUID> eventIds) {
        eventIds.forEach(eventId -> jdbc.sql("""
                        SELECT pg_advisory_xact_lock(
                            hashtextextended('reviewer-dossier-event-v1:' || :id, 0))
                        """)
                .param("id", eventId.toString())
                .query((row, number) -> Boolean.TRUE)
                .single());
    }

    private Optional<Stored> current(UUID mentionId) {
        return jdbc.sql("""
                        SELECT assignment_version, state, event_id, reason_code, policy_version,
                               material_fingerprint, created_at
                        FROM event_mention_assignment_versions
                        WHERE mention_id = :mentionId AND current
                        FOR UPDATE
                        """)
                .param("mentionId", mentionId)
                .query((row, number) -> new Stored(new EventMentionAssignment(
                        mentionId,
                        row.getLong("assignment_version"),
                        EventAssignmentState.valueOf(row.getString("state")),
                        Optional.ofNullable(row.getObject("event_id", UUID.class)),
                        row.getString("reason_code"),
                        row.getString("policy_version"),
                        row.getString("material_fingerprint").strip(),
                        row.getTimestamp("created_at").toInstant())))
                .optional();
    }

    private void publish(MentionAssignmentChange change, Optional<UUID> oldEventId, EventMentionAssignment assignment) {
        var message = new EventMentionAssignmentChanged(
                UUID.randomUUID(),
                EventMentionAssignmentChanged.CURRENT_SCHEMA_VERSION,
                change.mentionId(),
                assignment.assignmentVersion(),
                assignment.state(),
                oldEventId,
                assignment.eventId(),
                assignment.reasonCode(),
                assignment.policyVersion(),
                assignment.materialFingerprint(),
                change.correlationId(),
                change.causationId(),
                assignment.createdAt());
        jdbc.sql("""
                        INSERT INTO outbox_events (
                            event_id, aggregate_type, aggregate_id, aggregate_version, event_type, topic,
                            partition_key, correlation_id, causation_id, schema_version, payload,
                            status, attempt_count, available_at, created_at
                        ) VALUES (
                            :messageId, :aggregateType, :mentionId, :version, :eventType, :topic,
                            :partitionKey, :correlationId, :causationId, :schemaVersion, CAST(:payload AS JSONB),
                            'PENDING', 0, :createdAt, :createdAt
                        )
                        """)
                .param("messageId", message.messageId())
                .param("aggregateType", AGGREGATE_TYPE)
                .param("mentionId", message.mentionId())
                .param("version", message.assignmentVersion())
                .param("eventType", EventMentionAssignmentChanged.EVENT_TYPE)
                .param("topic", EventMentionAssignmentChanged.TOPIC)
                .param("partitionKey", message.mentionId().toString())
                .param("correlationId", message.correlationId())
                .param("causationId", message.causationId())
                .param("schemaVersion", message.schemaVersion())
                .param("payload", objectMapper.writeValueAsString(message))
                .param("createdAt", message.occurredAt().atOffset(ZoneOffset.UTC))
                .update();
    }

    private static String hash(String value) {
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    private record Stored(EventMentionAssignment assignment) {}
}
