package dev.vlfors.chainnews.candidates.internal.adapter.persistence;

import dev.vlfors.chainnews.candidates.internal.application.port.CandidateClaimLinkStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Types;
import java.util.List;
import java.util.UUID;

@Repository
class JdbcCandidateClaimLinkStore implements CandidateClaimLinkStore {
    private static final Logger log = LoggerFactory.getLogger(JdbcCandidateClaimLinkStore.class);

    private final JdbcClient jdbc;

    JdbcCandidateClaimLinkStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    @Transactional
    public Outcome apply(UUID messageId, ClaimLink link) {
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended('candidate-claim-link:' || :linkId, 0))")
                .param("linkId", link.linkId().toString())
                .query((row, number) -> Boolean.TRUE)
                .single();
        var duplicate = jdbc.sql("SELECT 1 FROM candidate_message_inbox WHERE message_id = :id")
                .param("id", messageId)
                .query(Integer.class)
                .optional()
                .isPresent();
        if (duplicate) return log(Outcome.DUPLICATE, link);
        var stored = jdbc.sql("SELECT version FROM candidate_claim_links WHERE link_id = :linkId")
                .param("linkId", link.linkId())
                .query(Long.class)
                .optional();
        if (stored.isPresent() && stored.orElseThrow() >= link.version()) {
            saveInbox(messageId, link);
            return log(Outcome.STALE, link);
        }
        jdbc.sql("""
                INSERT INTO candidate_claim_links (
                    link_id, cause_event_id, effect_event_id, status, strongest_kind,
                    publisher_count, link_fingerprint, version
                ) VALUES (:linkId, :cause, :effect, :status, :kind, :publishers, :fingerprint, :version)
                ON CONFLICT (link_id) DO UPDATE SET
                    status = EXCLUDED.status, strongest_kind = EXCLUDED.strongest_kind,
                    publisher_count = EXCLUDED.publisher_count, link_fingerprint = EXCLUDED.link_fingerprint,
                    version = EXCLUDED.version, updated_at = CURRENT_TIMESTAMP
                """)
                .param("linkId", link.linkId())
                .param("cause", link.causeEventId())
                .param("effect", link.effectEventId())
                .param("status", link.active() ? "ACTIVE" : "REMOVED")
                .param("kind", link.strongestKind(), Types.VARCHAR)
                .param("publishers", link.publisherCount())
                .param("fingerprint", link.linkFingerprint())
                .param("version", link.version())
                .update();
        // Without projected facts the target cannot be searched yet; its facts message marks it dirty.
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
    public List<ClaimSource> claimCauses(UUID targetEventId, boolean includeImplied) {
        return jdbc.sql("""
                SELECT cause_event_id, link_fingerprint, publisher_count, strongest_kind
                FROM candidate_claim_links
                WHERE effect_event_id = :targetId AND status = 'ACTIVE'
                  AND (strongest_kind = 'EXPLICIT' OR (:includeImplied AND strongest_kind = 'IMPLIED'))
                ORDER BY CASE strongest_kind WHEN 'EXPLICIT' THEN 0 ELSE 1 END, publisher_count DESC, cause_event_id
                """)
                .param("targetId", targetEventId)
                .param("includeImplied", includeImplied)
                .query((row, number) -> new ClaimSource(
                        row.getObject("cause_event_id", UUID.class),
                                row.getString("link_fingerprint").strip(),
                        row.getInt("publisher_count"),
                                row.getString("strongest_kind").strip()))
                .list();
    }

    private void saveInbox(UUID messageId, ClaimLink link) {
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

    private static Outcome log(Outcome outcome, ClaimLink link) {
        log.info(
                "candidate claim link outcome={} linkId={} version={} active={} kind={}",
                outcome,
                link.linkId(),
                link.version(),
                link.active(),
                link.strongestKind());
        return outcome;
    }
}
