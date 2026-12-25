package dev.vlfors.chainnews.candidates.internal.adapter.persistence;

import dev.vlfors.chainnews.candidates.internal.application.port.CandidatePendingPropositionStore;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

@Repository
class JdbcCandidatePendingPropositionStore implements CandidatePendingPropositionStore {
    private final JdbcClient jdbc;

    JdbcCandidatePendingPropositionStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    @Transactional
    public Outcome apply(UUID messageId, PendingBinding binding) {
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended('candidate-proposition-pending:' || :id, 0))")
                .param("id", binding.bindingId().toString())
                .query((row, number) -> Boolean.TRUE)
                .single();
        var duplicate = jdbc.sql("SELECT 1 FROM candidate_message_inbox WHERE message_id = :id")
                .param("id", messageId)
                .query(Integer.class)
                .optional()
                .isPresent();
        if (duplicate) return Outcome.DUPLICATE;
        var stored = jdbc.sql("SELECT version FROM candidate_proposition_pending WHERE binding_id = :id")
                .param("id", binding.bindingId())
                .query(Long.class)
                .optional();
        if (stored.isPresent() && stored.orElseThrow() >= binding.version()) {
            saveInbox(messageId, binding);
            return Outcome.STALE;
        }
        var previousResolved =
                jdbc.sql("""
                SELECT resolved_event_id FROM candidate_proposition_pending WHERE binding_id = :id
                """).param("id", binding.bindingId()).query(UUID.class).optional();
        jdbc.sql("""
                INSERT INTO candidate_proposition_pending (
                    binding_id, proposition_id, status, resolved_event_id, unresolved_mention_id, unresolved_side,
                    admissible_event_ids, binding_fingerprint, version
                ) VALUES (
                    :id, :propositionId, :status, :resolved, :mention, :side, CAST(:admissible AS UUID[]),
                    :fingerprint, :version
                )
                ON CONFLICT (binding_id) DO UPDATE SET
                    proposition_id = EXCLUDED.proposition_id,
                    status = EXCLUDED.status,
                    resolved_event_id = EXCLUDED.resolved_event_id,
                    unresolved_mention_id = EXCLUDED.unresolved_mention_id,
                    unresolved_side = EXCLUDED.unresolved_side,
                    admissible_event_ids = EXCLUDED.admissible_event_ids,
                    binding_fingerprint = EXCLUDED.binding_fingerprint, version = EXCLUDED.version,
                    updated_at = CURRENT_TIMESTAMP
                """)
                .param("id", binding.bindingId())
                .param("propositionId", binding.propositionId())
                .param("status", binding.status())
                .param("resolved", binding.resolvedEventId())
                .param("mention", binding.unresolvedMentionId())
                .param("side", binding.unresolvedSide())
                .param(
                        "admissible",
                        binding.admissibleEventIds().stream()
                                .map(UUID::toString)
                                .reduce((left, right) -> left + "," + right)
                                .map(value -> "{" + value + "}")
                                .orElse("{}"))
                .param("fingerprint", binding.fingerprint())
                .param("version", binding.version())
                .update();
        markDirty(binding.resolvedEventId());
        previousResolved.ifPresent(this::markDirty);
        saveInbox(messageId, binding);
        return Outcome.APPLIED;
    }

    @Override
    public List<UUID> openOwnedCausesOf(UUID targetEventId) {
        return jdbc.sql("""
                SELECT DISTINCT CASE pending.unresolved_side
                    WHEN 'CAUSE' THEN assignment.event_id
                    ELSE pending.resolved_event_id
                END AS source_event_id
                FROM candidate_proposition_pending pending
                JOIN candidate_mention_assignments assignment
                  ON assignment.mention_id=pending.unresolved_mention_id
                 AND assignment.state='ASSIGNED' AND assignment.event_id IS NOT NULL
                WHERE pending.status='PROMOTED'
                  AND ((pending.unresolved_side='CAUSE'
                        AND pending.resolved_event_id=:target
                        AND assignment.event_id<>:target)
                    OR (pending.unresolved_side='EFFECT'
                        AND assignment.event_id=:target
                        AND pending.resolved_event_id<>:target))
                ORDER BY source_event_id
                """).param("target", targetEventId).query(UUID.class).list();
    }

    private void markDirty(UUID eventId) {
        if (jdbc.sql("SELECT 1 FROM candidate_event_facts WHERE event_id = :id")
                .param("id", eventId)
                .query(Integer.class)
                .optional()
                .isPresent()) {
            JdbcCandidateEventFactsStore.markDirty(jdbc, eventId);
        }
    }

    private void saveInbox(UUID messageId, PendingBinding binding) {
        jdbc.sql("""
                INSERT INTO candidate_message_inbox (message_id, event_id, event_facts_version, payload_fingerprint)
                VALUES (:messageId, :eventId, :version, :fingerprint)
                """)
                .param("messageId", messageId)
                .param("eventId", binding.resolvedEventId())
                .param("version", binding.version())
                .param("fingerprint", binding.fingerprint())
                .update();
    }
}
