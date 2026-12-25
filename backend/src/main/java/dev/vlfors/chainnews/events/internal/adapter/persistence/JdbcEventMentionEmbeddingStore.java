package dev.vlfors.chainnews.events.internal.adapter.persistence;

import dev.vlfors.chainnews.events.internal.adapter.observability.ModelUsageTelemetry;
import dev.vlfors.chainnews.events.internal.application.embedding.EventMentionEmbedding;
import dev.vlfors.chainnews.events.internal.application.embedding.EventMentionEmbeddingIdentity;
import dev.vlfors.chainnews.events.internal.application.port.EventMentionEmbeddingStore;
import dev.vlfors.chainnews.events.internal.application.port.ModelTokenUsage;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.Array;
import java.sql.SQLException;
import java.sql.Types;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

@Repository
class JdbcEventMentionEmbeddingStore implements EventMentionEmbeddingStore {

    private final JdbcClient jdbcClient;

    private final ModelUsageTelemetry usageTelemetry;

    JdbcEventMentionEmbeddingStore(JdbcClient jdbcClient, ModelUsageTelemetry usageTelemetry) {
        this.jdbcClient = jdbcClient;
        this.usageTelemetry = usageTelemetry;
    }

    @Override
    public Optional<EventMentionEmbedding> find(EventMentionEmbeddingIdentity identity) {
        return jdbcClient
                .sql("""
                        SELECT id,
                               mention_id,
                               classification_version,
                               representation_version,
                               representation_hash,
                               representation,
                               provider,
                               model,
                               model_version,
                               embedding
                        FROM event_mention_embeddings
                        WHERE mention_id = :mentionId
                          AND classification_version = :classificationVersion
                          AND representation_version = :representationVersion
                          AND representation_hash = :representationHash
                          AND provider = :provider
                          AND model = :model
                          AND model_version = :modelVersion
                        """)
                .param("mentionId", identity.mentionId())
                .param("classificationVersion", identity.classificationVersion())
                .param("representationVersion", identity.representationVersion())
                .param("representationHash", identity.representationHash())
                .param("provider", identity.provider())
                .param("model", identity.model())
                .param("modelVersion", identity.modelVersion())
                .query((row, rowNumber) -> new EventMentionEmbedding(
                        row.getObject("id", UUID.class),
                        new EventMentionEmbeddingIdentity(
                                row.getObject("mention_id", UUID.class),
                                row.getLong("classification_version"),
                                row.getString("representation_version"),
                                row.getString("representation_hash"),
                                row.getString("provider"),
                                row.getString("model"),
                                row.getString("model_version")),
                        row.getString("representation"),
                        vector(row.getArray("embedding"))))
                .optional();
    }

    @Override
    public EventMentionEmbedding saveIfAbsent(EventMentionEmbedding embedding) {
        var identity = embedding.identity();
        var insertedId = jdbcClient
                .sql("""
                        INSERT INTO event_mention_embeddings (
                            id,
                            mention_id,
                            classification_version,
                            representation_version,
                            representation_hash,
                            representation,
                            provider,
                            model,
                            model_version,
                            dimensions,
                            embedding,
                            input_tokens
                        )
                        VALUES (
                            :id,
                            :mentionId,
                            :classificationVersion,
                            :representationVersion,
                            :representationHash,
                            :representation,
                            :provider,
                            :model,
                            :modelVersion,
                            :dimensions,
                            CAST(:embedding AS REAL[]),
                            :inputTokens
                        )
                        ON CONFLICT (
                            mention_id,
                            classification_version,
                            representation_version,
                            representation_hash,
                            provider,
                            model,
                            model_version
                        ) DO NOTHING
                        RETURNING id
                        """)
                .param("id", embedding.id())
                .param("mentionId", identity.mentionId())
                .param("classificationVersion", identity.classificationVersion())
                .param("representationVersion", identity.representationVersion())
                .param("representationHash", identity.representationHash())
                .param("representation", embedding.representation())
                .param("provider", identity.provider())
                .param("model", identity.model())
                .param("modelVersion", identity.modelVersion())
                .param("dimensions", embedding.dimensions())
                .param("embedding", arrayLiteral(embedding))
                .param("inputTokens", embedding.inputTokens(), Types.INTEGER)
                .query(UUID.class)
                .optional();

        if (insertedId.isPresent()) {
            usageTelemetry.recorded(
                    ModelUsageTelemetry.EMBEDDING,
                    embedding.inputTokens() == null ? null : new ModelTokenUsage(embedding.inputTokens(), null, null),
                    1);
            return embedding;
        }
        return find(identity)
                .orElseThrow(() -> new IllegalStateException("Embedding conflict occurred without a stored row"));
    }

    private static String arrayLiteral(EventMentionEmbedding embedding) {
        return embedding.vector().stream().map(String::valueOf).collect(Collectors.joining(",", "{", "}"));
    }

    private static List<Float> vector(Array array) {
        try {
            var raw = (Object[]) array.getArray();
            var values = new ArrayList<Float>(raw.length);
            for (var value : raw) {
                values.add(((Number) value).floatValue());
            }
            return List.copyOf(values);
        } catch (SQLException exception) {
            throw new IllegalStateException("Could not read stored embedding vector", exception);
        }
    }
}
