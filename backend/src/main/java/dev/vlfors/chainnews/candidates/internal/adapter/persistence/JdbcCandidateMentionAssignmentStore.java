package dev.vlfors.chainnews.candidates.internal.adapter.persistence;

import dev.vlfors.chainnews.candidates.internal.application.port.CandidateMentionAssignmentStore;
import dev.vlfors.chainnews.events.assignments.EventMentionAssignmentChanged;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Types;
import java.util.LinkedHashSet;
import java.util.Optional;
import java.util.UUID;

@Repository
class JdbcCandidateMentionAssignmentStore implements CandidateMentionAssignmentStore {
    private final JdbcClient jdbc;

    JdbcCandidateMentionAssignmentStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    @Transactional
    public Outcome apply(UUID messageId, EventMentionAssignmentChanged change) {
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended('candidate-assignment:' || :id, 0))")
                .param("id", change.mentionId().toString())
                .query((row, number) -> Boolean.TRUE)
                .single();
        if (jdbc.sql("SELECT 1 FROM candidate_assignment_inbox WHERE message_id = :id")
                .param("id", messageId)
                .query(Integer.class)
                .optional()
                .isPresent()) return Outcome.DUPLICATE;
        var current = jdbc.sql("""
                        SELECT assignment_version, event_id
                        FROM candidate_mention_assignments
                        WHERE mention_id = :id
                        """)
                .param("id", change.mentionId())
                .query((row, number) -> new ProjectedAssignment(
                        row.getLong("assignment_version"), Optional.ofNullable(row.getObject("event_id", UUID.class))))
                .optional();
        if (current.isPresent() && current.orElseThrow().version() >= change.assignmentVersion()) {
            inbox(messageId, change);
            return Outcome.STALE;
        }
        jdbc.sql("""
                        INSERT INTO candidate_mention_assignments (
                            mention_id, assignment_version, state, event_id, material_fingerprint
                        ) VALUES (:mentionId, :version, :state, :eventId, :fingerprint)
                        ON CONFLICT (mention_id) DO UPDATE SET
                            assignment_version = EXCLUDED.assignment_version,
                            state = EXCLUDED.state,
                            event_id = EXCLUDED.event_id,
                            material_fingerprint = EXCLUDED.material_fingerprint,
                            updated_at = CURRENT_TIMESTAMP
                        """)
                .param("mentionId", change.mentionId())
                .param("version", change.assignmentVersion())
                .param("state", change.state().name())
                .param("eventId", change.newEventId().orElse(null), Types.OTHER)
                .param("fingerprint", change.materialFingerprint())
                .update();
        var impacted = new LinkedHashSet<UUID>();
        current.flatMap(ProjectedAssignment::eventId).ifPresent(impacted::add);
        change.oldEventId().ifPresent(impacted::add);
        change.newEventId().ifPresent(impacted::add);
        impacted.forEach(this::dirty);
        inbox(messageId, change);
        return Outcome.APPLIED;
    }

    private void dirty(UUID eventId) {
        if (jdbc.sql("SELECT 1 FROM candidate_event_facts WHERE event_id = :id")
                .param("id", eventId)
                .query(Integer.class)
                .optional()
                .isPresent()) {
            JdbcCandidateEventFactsStore.markDirty(jdbc, eventId);
        }
    }

    private void inbox(UUID messageId, EventMentionAssignmentChanged change) {
        jdbc.sql("""
                        INSERT INTO candidate_assignment_inbox (message_id, mention_id, assignment_version)
                        VALUES (:messageId, :mentionId, :version)
                        """)
                .param("messageId", messageId)
                .param("mentionId", change.mentionId())
                .param("version", change.assignmentVersion())
                .update();
    }

    private record ProjectedAssignment(long version, Optional<UUID> eventId) {}
}
