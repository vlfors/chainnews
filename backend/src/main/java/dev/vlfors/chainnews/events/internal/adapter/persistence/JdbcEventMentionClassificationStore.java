package dev.vlfors.chainnews.events.internal.adapter.persistence;

import dev.vlfors.chainnews.events.internal.application.classification.EventMentionClassification;
import dev.vlfors.chainnews.events.internal.application.event.EventMentionResolutionRequested;
import dev.vlfors.chainnews.events.internal.application.port.EventMentionClassificationStore;
import dev.vlfors.chainnews.events.internal.application.port.EventMentionResolutionRequestPublisher;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.util.HexFormat;
import java.util.Objects;
import java.util.UUID;
import java.sql.Types;

@Repository
class JdbcEventMentionClassificationStore implements EventMentionClassificationStore {
    private final JdbcClient jdbc;
    private final EventMentionResolutionRequestPublisher requests;
    private final Clock clock;

    JdbcEventMentionClassificationStore(JdbcClient jdbc, EventMentionResolutionRequestPublisher requests, Clock clock) {
        this.jdbc = jdbc;
        this.requests = requests;
        this.clock = clock;
    }

    @Override
    @Transactional
    public Result classify(EventMentionClassification classification) {
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended('mention-classification:' || :id, 0))")
                .param("id", classification.mentionId().toString())
                .query((row, number) -> Boolean.TRUE)
                .single();
        var mention = jdbc.sql("""
                        SELECT mention.raw_type_label, mention.extraction_run_id, run.article_id
                        FROM event_mentions mention
                        JOIN event_extraction_runs run ON run.id = mention.extraction_run_id
                        WHERE mention.id = :id
                        """)
                .param("id", classification.mentionId())
                .query((row, number) -> new Mention(
                        row.getString("raw_type_label"),
                        row.getObject("extraction_run_id", UUID.class),
                        row.getObject("article_id", UUID.class)))
                .optional()
                .orElseThrow(
                        () -> new IllegalArgumentException("event mention not found: " + classification.mentionId()));
        var mappedType = classification.mappedType() == null
                ? null
                : classification.mappedType().name();
        var fingerprint =
                hash(mention.rawTypeLabel() + "|" + classification.state().name() + "|"
                        + Objects.toString(mappedType, "-") + "|" + classification.policyVersion());
        var current = jdbc.sql("""
                        SELECT version, material_fingerprint
                        FROM event_mention_classification_versions
                        WHERE mention_id = :id AND current
                        FOR UPDATE
                        """)
                .param("id", classification.mentionId())
                .query((row, number) -> new Current(
                        row.getLong("version"),
                        row.getString("material_fingerprint").strip()))
                .single();
        if (current.fingerprint().equals(fingerprint)) return Result.UNCHANGED;

        jdbc.sql("""
                        UPDATE event_mention_classification_versions SET current = FALSE
                        WHERE mention_id = :id AND current
                        """).param("id", classification.mentionId()).update();
        var next = current.version() + 1;
        jdbc.sql("""
                        INSERT INTO event_mention_classification_versions (
                            mention_id, version, raw_type_label, mapped_event_type, state, reason_code,
                            policy_version, material_fingerprint, supersedes_version, current
                        ) VALUES (
                            :mentionId, :version, :rawType, :mappedType, :state, :reason,
                            :policy, :fingerprint, :supersedes, TRUE
                        )
                        """)
                .param("mentionId", classification.mentionId())
                .param("version", next)
                .param("rawType", mention.rawTypeLabel())
                .param("mappedType", mappedType, Types.VARCHAR)
                .param("state", classification.state().name())
                .param("reason", classification.reasonCode())
                .param("policy", classification.policyVersion())
                .param("fingerprint", fingerprint)
                .param("supersedes", current.version())
                .update();
        jdbc.sql("""
                        UPDATE event_mentions
                        SET event_type = :mappedType, classification_state = :state
                        WHERE id = :id
                        """)
                .param("mappedType", mappedType, Types.VARCHAR)
                .param("state", classification.state().name())
                .param("id", classification.mentionId())
                .update();
        requests.publish(new EventMentionResolutionRequested(
                UUID.randomUUID(),
                mention.runId(),
                clock.instant(),
                EventMentionResolutionRequested.CURRENT_SCHEMA_VERSION,
                classification.mentionId(),
                mention.runId(),
                mention.articleId()));
        return Result.APPLIED;
    }

    private static String hash(String value) {
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    private record Mention(String rawTypeLabel, UUID runId, UUID articleId) {}

    private record Current(long version, String fingerprint) {}
}
