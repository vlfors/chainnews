package dev.vlfors.chainnews.events.internal.adapter.persistence;

import dev.vlfors.chainnews.events.internal.application.embedding.PersistedEventMention;
import dev.vlfors.chainnews.events.internal.application.extraction.EventArgument;
import dev.vlfors.chainnews.events.internal.application.extraction.EventMention;
import dev.vlfors.chainnews.events.internal.application.extraction.EventModality;
import dev.vlfors.chainnews.events.internal.application.extraction.EventTrigger;
import dev.vlfors.chainnews.events.internal.application.extraction.EventType;
import dev.vlfors.chainnews.events.internal.application.extraction.EvidenceReference;
import dev.vlfors.chainnews.events.internal.application.extraction.MentionedTime;
import dev.vlfors.chainnews.events.internal.application.port.PersistedEventMentionReader;
import dev.vlfors.chainnews.events.internal.application.resolution.time.PublicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
class JdbcPersistedEventMentionReader implements PersistedEventMentionReader {

    private final JdbcClient jdbcClient;
    private final ObjectMapper objectMapper;

    JdbcPersistedEventMentionReader(JdbcClient jdbcClient, ObjectMapper objectMapper) {
        this.jdbcClient = jdbcClient;
        this.objectMapper = objectMapper;
    }

    @Override
    public Optional<PersistedEventMention> findById(UUID mentionId) {
        return jdbcClient
                .sql("""
                        SELECT m.id,
                               m.extraction_run_id,
                               r.article_id,
                               r.content_hash,
                               m.event_type,
                               m.raw_type_label,
                               m.classification_state,
                               classification.version AS classification_version,
                               m.statement,
                               m.modality,
                               m.trigger::text AS trigger,
                               m.arguments::text AS arguments,
                               m.event_time::text AS event_time,
                               m.evidence::text AS evidence,
                               a.published_at,
                               a.language,
                               EXISTS (
                                   SELECT 1 FROM event_relation_claims c
                                   WHERE c.cause_mention_id = m.id
                                     AND NOT c.negated
                               ) AS restated_cause
                        FROM event_mentions m
                        JOIN event_extraction_runs r
                          ON r.id = m.extraction_run_id
                        JOIN articles a
                          ON a.id = r.article_id
                        JOIN event_mention_classification_versions classification
                          ON classification.mention_id = m.id
                         AND classification.current
                        WHERE m.id = :mentionId
                        """)
                .param("mentionId", mentionId)
                .query((row, rowNumber) -> new PersistedEventMention(
                        row.getObject("id", UUID.class),
                        row.getObject("extraction_run_id", UUID.class),
                        new EventMention(
                                row.getObject("article_id", UUID.class),
                                row.getString("content_hash"),
                                eventType(row.getString("event_type")),
                                row.getString("statement"),
                                EventModality.valueOf(row.getString("modality")),
                                readNullable(row.getString("trigger"), EventTrigger.class),
                                readList(row.getString("arguments"), EventArgument[].class).stream()
                                        .filter(argument -> argument.role() != null)
                                        .toList(),
                                read(row.getString("event_time"), MentionedTime.class),
                                readList(row.getString("evidence"), EvidenceReference[].class),
                                row.getString("raw_type_label")),
                        new PublicationContext(row.getTimestamp("published_at").toInstant(), row.getString("language")),
                        row.getBoolean("restated_cause"),
                        row.getString("classification_state"),
                        row.getLong("classification_version")))
                .optional();
    }

    private static EventType eventType(String value) {
        return value == null ? null : EventType.valueOf(value);
    }

    private <T> T read(String json, Class<T> type) {
        try {
            return objectMapper.readValue(json, type);
        } catch (RuntimeException exception) {
            throw new IllegalStateException(
                    "Stored event mention contains invalid " + type.getSimpleName() + " JSON", exception);
        }
    }

    private <T> T readNullable(String json, Class<T> type) {
        return json == null ? null : read(json, type);
    }

    private <T> List<T> readList(String json, Class<T[]> arrayType) {
        return List.of(read(json, arrayType));
    }
}
