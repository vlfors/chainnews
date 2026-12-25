package dev.vlfors.chainnews.ingestion.internal.adapter.persistence;

import dev.vlfors.chainnews.ingestion.internal.application.port.IngestionCheckpointStore;
import dev.vlfors.chainnews.ingestion.internal.domain.NewsQuery;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;

@Repository
public class JdbcIngestionCheckpointStore implements IngestionCheckpointStore {

    private final JdbcClient jdbcClient;

    public JdbcIngestionCheckpointStore(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    @Override
    public Optional<Instant> find(UUID sourceId, NewsQuery query) {
        return jdbcClient
                .sql("""
                        SELECT checkpoint_at
                        FROM ingestion_checkpoints
                        WHERE source_id = :sourceId
                          AND query_key = :queryKey
                        """)
                .param("sourceId", sourceId)
                .param("queryKey", queryKey(query))
                .query(OffsetDateTime.class)
                .optional()
                .map(OffsetDateTime::toInstant);
    }

    @Override
    @Transactional
    public void save(UUID sourceId, NewsQuery query, Instant checkpoint) {
        jdbcClient
                .sql("""
                        INSERT INTO ingestion_checkpoints (
                            source_id,
                            query_key,
                            query,
                            language,
                            country,
                            checkpoint_at,
                            updated_at
                        )
                        VALUES (
                            :sourceId,
                            :queryKey,
                            :query,
                            :language,
                            :country,
                            :checkpointAt,
                            CURRENT_TIMESTAMP
                        )
                        ON CONFLICT (source_id, query_key)
                        DO UPDATE SET
                            query = EXCLUDED.query,
                            language = EXCLUDED.language,
                            country = EXCLUDED.country,
                            checkpoint_at = GREATEST(
                                ingestion_checkpoints.checkpoint_at,
                                EXCLUDED.checkpoint_at
                            ),
                            updated_at = CURRENT_TIMESTAMP
                        """)
                .param("sourceId", sourceId)
                .param("queryKey", queryKey(query))
                .param("query", query.query())
                .param("language", query.language())
                .param("country", query.country())
                .param("checkpointAt", checkpoint.atOffset(ZoneOffset.UTC))
                .update();
    }

    static String queryKey(NewsQuery query) {
        var identity = String.join("\u0000", query.query(), query.language(), query.country());
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(identity.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }
}
