package dev.vlfors.chainnews.events.internal.adapter.persistence;

import dev.vlfors.chainnews.events.internal.application.extraction.EventModality;
import dev.vlfors.chainnews.events.internal.application.extraction.EventType;
import dev.vlfors.chainnews.events.internal.application.normalization.EventMentionNormalizationDescriptor;
import dev.vlfors.chainnews.events.internal.application.normalization.NormalizationReplayConflictException;
import dev.vlfors.chainnews.events.internal.application.normalization.NormalizedEventArgument;
import dev.vlfors.chainnews.events.internal.application.normalization.NormalizedEventMention;
import dev.vlfors.chainnews.events.internal.application.port.EventMentionNormalizationStore;
import dev.vlfors.chainnews.events.internal.application.resolution.time.NormalizedEventTime;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.sql.Types;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
class JdbcEventMentionNormalizationStore implements EventMentionNormalizationStore {

    private final JdbcClient jdbcClient;
    private final ObjectMapper objectMapper;

    JdbcEventMentionNormalizationStore(JdbcClient jdbcClient, ObjectMapper objectMapper) {
        this.jdbcClient = jdbcClient;
        this.objectMapper = objectMapper;
    }

    @Override
    public Optional<NormalizedEventMention> find(UUID mentionId, EventMentionNormalizationDescriptor descriptor) {
        return jdbcClient
                .sql("""
                        SELECT id,
                               normalization_hash,
                               event_type,
                               raw_type_label,
                               classification_state,
                               classification_version,
                               normalized_description,
                               modality,
                               normalized_trigger,
                               normalized_participants::text AS participants,
                               normalized_locations::text AS locations,
                               normalized_time::text AS normalized_time
                        FROM event_mention_normalizations
                        WHERE mention_id = :mentionId
                          AND normalization_version = :normalizationVersion
                          AND entity_resolution_version = :entityResolutionVersion
                        ORDER BY classification_version DESC
                        LIMIT 1
                        """)
                .param("mentionId", mentionId)
                .param("normalizationVersion", descriptor.normalizationVersion())
                .param("entityResolutionVersion", descriptor.entityResolutionVersion())
                .query((row, rowNumber) -> new NormalizedEventMention(
                        row.getObject("id", UUID.class),
                        mentionId,
                        descriptor,
                        row.getString("normalization_hash"),
                        eventType(row.getString("event_type")),
                        row.getString("normalized_description"),
                        EventModality.valueOf(row.getString("modality")),
                        Optional.ofNullable(row.getString("normalized_trigger")),
                        readArguments(row.getString("participants")),
                        readArguments(row.getString("locations")),
                        objectMapper.readValue(row.getString("normalized_time"), NormalizedEventTime.class),
                        row.getString("raw_type_label"),
                        row.getString("classification_state"),
                        row.getLong("classification_version")))
                .optional();
    }

    @Override
    @Transactional
    public NormalizedEventMention saveIfAbsent(NormalizedEventMention mention) {
        jdbcClient
                .sql("""
                        INSERT INTO event_mention_normalizations (
                            id,
                            mention_id,
                            normalization_version,
                            entity_resolution_version,
                            normalization_hash,
                            event_type,
                            raw_type_label,
                            classification_state,
                            classification_version,
                            normalized_description,
                            modality,
                            normalized_trigger,
                            normalized_participants,
                            normalized_locations,
                            normalized_time
                        )
                        VALUES (
                            :id,
                            :mentionId,
                            :normalizationVersion,
                            :entityResolutionVersion,
                            :normalizationHash,
                            :eventType,
                            :rawTypeLabel,
                            :classificationState,
                            :classificationVersion,
                            :normalizedDescription,
                            :modality,
                            :normalizedTrigger,
                            CAST(:normalizedParticipants AS JSONB),
                            CAST(:normalizedLocations AS JSONB),
                            CAST(:normalizedTime AS JSONB)
                        )
                        ON CONFLICT (
                            mention_id,
                            normalization_version,
                            entity_resolution_version,
                            classification_version
                        ) DO NOTHING
                        """)
                .param("id", mention.normalizationId())
                .param("mentionId", mention.mentionId())
                .param("normalizationVersion", mention.descriptor().normalizationVersion())
                .param("entityResolutionVersion", mention.descriptor().entityResolutionVersion())
                .param("normalizationHash", mention.normalizationHash())
                .param(
                        "eventType",
                        mention.eventType() == null ? null : mention.eventType().name(),
                        Types.VARCHAR)
                .param("rawTypeLabel", mention.rawTypeLabel())
                .param("classificationState", mention.classificationState())
                .param("classificationVersion", mention.classificationVersion())
                .param("normalizedDescription", mention.description())
                .param("modality", mention.modality().name())
                .param("normalizedTrigger", mention.trigger().orElse(null), Types.VARCHAR)
                .param("normalizedParticipants", json(mention.participants()))
                .param("normalizedLocations", json(mention.locations()))
                .param("normalizedTime", json(mention.time()))
                .update();
        var stored = find(mention.mentionId(), mention.descriptor(), mention.classificationVersion())
                .orElseThrow();
        if (!stored.normalizationHash().equals(mention.normalizationHash())) {
            throw new NormalizationReplayConflictException(mention.mentionId(), mention.descriptor());
        }
        return stored;
    }

    private List<NormalizedEventArgument> readArguments(String json) {
        return List.of(objectMapper.readValue(json, NormalizedEventArgument[].class));
    }

    private Optional<NormalizedEventMention> find(
            UUID mentionId, EventMentionNormalizationDescriptor descriptor, long classificationVersion) {
        return find(mentionId, descriptor).filter(value -> value.classificationVersion() == classificationVersion);
    }

    private String json(Object value) {
        return objectMapper.valueToTree(value).toString();
    }

    private static EventType eventType(String value) {
        return value == null ? null : EventType.valueOf(value);
    }
}
