package dev.vlfors.chainnews.events.internal.adapter.persistence;

import dev.vlfors.chainnews.events.causalcontext.EventEvidenceItem;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.OffsetDateTime;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Records the evidence set of an Event membership version once. The caller must hold
 * the Event row lock so the membership version and its active assignments agree.
 */
@Component
class EventEvidenceHistory {
    private final JdbcClient jdbc;
    private final ObjectMapper objectMapper;

    EventEvidenceHistory(JdbcClient jdbc, ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
    }

    void record(UUID eventId, long membershipVersion) {
        var exists = jdbc.sql("""
                SELECT 1 FROM event_evidence_history WHERE event_id = :eventId AND membership_version = :version
                """)
                .param("eventId", eventId)
                .param("version", membershipVersion)
                .query(Integer.class)
                .optional();
        if (exists.isPresent()) return;
        var items = currentItems(eventId);
        jdbc.sql("""
                INSERT INTO event_evidence_history (event_id, membership_version, evidence_set_fingerprint, items)
                VALUES (:eventId, :version, :fingerprint, CAST(:items AS JSONB))
                ON CONFLICT (event_id, membership_version) DO NOTHING
                """)
                .param("eventId", eventId)
                .param("version", membershipVersion)
                .param("fingerprint", setFingerprint(items))
                .param("items", objectMapper.writeValueAsString(items))
                .update();
    }

    private List<EventEvidenceItem> currentItems(UUID eventId) {
        return jdbc.sql("""
                SELECT mention.id AS mention_id, run.article_id, article.publisher, article.published_at,
                       article.language, mention.statement, run.content_hash,
                       (mention.evidence->0->>'startOffset')::integer AS start_offset,
                       (mention.evidence->0->>'endOffset')::integer AS end_offset,
                       coalesce(mention.evidence->0->>'text', mention.evidence->0->>'quote', mention.statement) AS quote
                FROM event_mention_assignments assignment
                JOIN event_mentions mention ON mention.id = assignment.mention_id
                JOIN event_extraction_runs run ON run.id = mention.extraction_run_id
                JOIN articles article ON article.id = run.article_id
                WHERE assignment.event_id = :eventId AND assignment.active
                ORDER BY mention.id
                """)
                .param("eventId", eventId)
                .query((row, number) -> {
                    var mentionId = row.getObject("mention_id", UUID.class);
                    var articleId = row.getObject("article_id", UUID.class);
                    var statement = row.getString("statement").strip();
                    var quote = row.getString("quote");
                    return new EventEvidenceItem(
                            mentionId,
                            articleId,
                            row.getString("publisher").strip(),
                            row.getObject("published_at", OffsetDateTime.class).toInstant(),
                            row.getString("language").strip(),
                            statement,
                            sha256(articleId + "\0" + mentionId + "\0" + statement),
                            row.getString("content_hash"),
                            row.getObject("start_offset", Integer.class),
                            row.getObject("end_offset", Integer.class),
                            quote == null ? null : sha256(quote));
                })
                .list();
    }

    static String setFingerprint(List<EventEvidenceItem> items) {
        return sha256(items.stream()
                .map(EventEvidenceItem::provenanceFingerprint)
                .sorted()
                .collect(Collectors.joining(",")));
    }

    static String sha256(String value) {
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
