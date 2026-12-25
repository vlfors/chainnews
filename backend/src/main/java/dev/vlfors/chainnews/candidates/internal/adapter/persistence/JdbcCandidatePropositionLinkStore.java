package dev.vlfors.chainnews.candidates.internal.adapter.persistence;

import dev.vlfors.chainnews.candidates.internal.application.port.CandidatePropositionLinkStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

@Repository
class JdbcCandidatePropositionLinkStore implements CandidatePropositionLinkStore {
    private static final Logger log = LoggerFactory.getLogger(JdbcCandidatePropositionLinkStore.class);
    private final JdbcClient jdbc;

    JdbcCandidatePropositionLinkStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    @Transactional
    public Outcome apply(UUID messageId, PropositionLink link) {
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended('candidate-proposition-link:' || :linkId, 0))")
                .param("linkId", link.linkId().toString())
                .query((row, number) -> Boolean.TRUE)
                .single();
        var duplicate = jdbc.sql("SELECT 1 FROM candidate_message_inbox WHERE message_id = :id")
                .param("id", messageId)
                .query(Integer.class)
                .optional()
                .isPresent();
        if (duplicate) return log(Outcome.DUPLICATE, link);
        var stored = jdbc.sql("SELECT version FROM candidate_proposition_links WHERE link_id = :linkId")
                .param("linkId", link.linkId())
                .query(Long.class)
                .optional();
        if (stored.isPresent() && stored.orElseThrow() >= link.version()) {
            saveInbox(messageId, link);
            return log(Outcome.STALE, link);
        }
        jdbc.sql("""
                INSERT INTO candidate_proposition_links (
                    link_id, cause_event_id, effect_event_id, status, positive_count, link_fingerprint, version
                ) VALUES (:linkId, :cause, :effect, :status, :positiveCount, :fingerprint, :version)
                ON CONFLICT (link_id) DO UPDATE SET
                    status = EXCLUDED.status, positive_count = EXCLUDED.positive_count,
                    link_fingerprint = EXCLUDED.link_fingerprint, version = EXCLUDED.version,
                    updated_at = CURRENT_TIMESTAMP
                """)
                .param("linkId", link.linkId())
                .param("cause", link.causeEventId())
                .param("effect", link.effectEventId())
                .param("status", link.active() ? "ACTIVE" : "REMOVED")
                .param("positiveCount", link.positiveCount())
                .param("fingerprint", link.linkFingerprint())
                .param("version", link.version())
                .update();
        var targetKnown = jdbc.sql("SELECT 1 FROM candidate_event_facts WHERE event_id = :id")
                .param("id", link.effectEventId())
                .query(Integer.class)
                .optional()
                .isPresent();
        if (targetKnown) JdbcCandidateEventFactsStore.markDirty(jdbc, link.effectEventId());
        saveInbox(messageId, link);
        return log(Outcome.APPLIED, link);
    }

    @Override
    public List<PropositionSource> positiveCauses(UUID targetEventId) {
        return jdbc.sql("""
                SELECT cause_event_id, link_fingerprint, positive_count
                FROM candidate_proposition_links
                WHERE effect_event_id = :targetId AND status = 'ACTIVE'
                ORDER BY cause_event_id
                """)
                .param("targetId", targetEventId)
                .query((row, number) -> new PropositionSource(
                        row.getObject("cause_event_id", UUID.class),
                        row.getString("link_fingerprint").strip(),
                        row.getInt("positive_count")))
                .list();
    }

    private void saveInbox(UUID messageId, PropositionLink link) {
        jdbc.sql("""
                INSERT INTO candidate_message_inbox (message_id, event_id, event_facts_version, payload_fingerprint)
                VALUES (:messageId, :linkId, :version, :fingerprint)
                """)
                .param("messageId", messageId)
                .param("linkId", link.linkId())
                .param("version", link.version())
                .param("fingerprint", link.linkFingerprint())
                .update();
    }

    private static Outcome log(Outcome outcome, PropositionLink link) {
        log.info(
                "candidate proposition link outcome={} linkId={} version={} active={}",
                outcome,
                link.linkId(),
                link.version(),
                link.active());
        return outcome;
    }
}
