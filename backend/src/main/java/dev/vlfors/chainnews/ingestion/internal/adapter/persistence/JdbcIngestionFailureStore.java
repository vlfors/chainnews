package dev.vlfors.chainnews.ingestion.internal.adapter.persistence;

import dev.vlfors.chainnews.ingestion.internal.application.port.IngestionFailureDecision;
import dev.vlfors.chainnews.ingestion.internal.application.port.IngestionFailureStore;
import dev.vlfors.chainnews.ingestion.internal.application.port.NewsFetchFailure;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Types;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.UUID;

@Repository
public class JdbcIngestionFailureStore implements IngestionFailureStore {

    private final JdbcClient jdbcClient;
    private final int maxAttempts;

    public JdbcIngestionFailureStore(JdbcClient jdbcClient, IngestionFailureProperties properties) {
        this.jdbcClient = jdbcClient;
        this.maxAttempts = properties.maxAttempts();
    }

    @Override
    @Transactional
    public IngestionFailureDecision record(UUID ingestionRunId, UUID sourceId, NewsFetchFailure failure) {
        var failureKey = failureKey(failure.location());
        jdbcClient
                .sql("""
                        INSERT INTO article_ingestion_failures (
                            id,
                            source_id,
                            failure_key,
                            location,
                            published_at,
                            error_code,
                            retryable,
                            state,
                            attempt_count,
                            first_failed_at,
                            last_failed_at,
                            last_ingestion_run_id,
                            last_error
                        )
                        VALUES (
                            :id,
                            :sourceId,
                            :failureKey,
                            :location,
                            :publishedAt,
                            :errorCode,
                            :retryable,
                            'RETRY',
                            0,
                            CURRENT_TIMESTAMP,
                            CURRENT_TIMESTAMP,
                            NULL,
                            :lastError
                        )
                        ON CONFLICT (source_id, failure_key) DO NOTHING
                        """)
                .param("id", UUID.randomUUID())
                .param("sourceId", sourceId)
                .param("failureKey", failureKey)
                .param("location", failure.location())
                .param(
                        "publishedAt",
                        failure.publishedAt() == null
                                ? null
                                : failure.publishedAt().atOffset(ZoneOffset.UTC),
                        Types.TIMESTAMP_WITH_TIMEZONE)
                .param("errorCode", failure.type().name())
                .param("retryable", failure.isRetryable())
                .param("lastError", failure.reason())
                .update();

        var current = jdbcClient
                .sql("""
                        SELECT state, attempt_count, last_ingestion_run_id
                        FROM article_ingestion_failures
                        WHERE source_id = :sourceId
                          AND failure_key = :failureKey
                        FOR UPDATE
                        """)
                .param("sourceId", sourceId)
                .param("failureKey", failureKey)
                .query((resultSet, rowNumber) -> new FailureRow(
                        resultSet.getString("state"),
                        resultSet.getInt("attempt_count"),
                        resultSet.getObject("last_ingestion_run_id", UUID.class)))
                .single();

        if ("DEAD".equals(current.state()) || "RESOLVED".equals(current.state())) {
            return IngestionFailureDecision.DEAD;
        }
        if (ingestionRunId.equals(current.lastIngestionRunId())) {
            return "RETRY".equals(current.state()) ? IngestionFailureDecision.RETRY : IngestionFailureDecision.DEAD;
        }

        int attemptCount = current.attemptCount() + 1;
        var decision = failure.isRetryable() && attemptCount < maxAttempts
                ? IngestionFailureDecision.RETRY
                : IngestionFailureDecision.DEAD;
        jdbcClient
                .sql("""
                        UPDATE article_ingestion_failures
                        SET location = :location,
                            published_at = :publishedAt,
                            error_code = :errorCode,
                            retryable = :retryable,
                            state = :state,
                            attempt_count = :attemptCount,
                            last_failed_at = CURRENT_TIMESTAMP,
                            last_ingestion_run_id = :ingestionRunId,
                            last_error = :lastError,
                            resolved_at = NULL,
                            updated_at = CURRENT_TIMESTAMP
                        WHERE source_id = :sourceId
                          AND failure_key = :failureKey
                        """)
                .param("location", failure.location())
                .param(
                        "publishedAt",
                        failure.publishedAt() == null
                                ? null
                                : failure.publishedAt().atOffset(ZoneOffset.UTC),
                        Types.TIMESTAMP_WITH_TIMEZONE)
                .param("errorCode", failure.type().name())
                .param("retryable", failure.isRetryable())
                .param("state", decision.name())
                .param("attemptCount", attemptCount)
                .param("ingestionRunId", ingestionRunId)
                .param("lastError", failure.reason())
                .param("sourceId", sourceId)
                .param("failureKey", failureKey)
                .update();
        return decision;
    }

    @Override
    @Transactional
    public void resolve(UUID sourceId, String location) {
        jdbcClient
                .sql("""
                        UPDATE article_ingestion_failures
                        SET state = 'RESOLVED',
                            resolved_at = CURRENT_TIMESTAMP,
                            updated_at = CURRENT_TIMESTAMP
                        WHERE source_id = :sourceId
                          AND failure_key = :failureKey
                          AND state <> 'RESOLVED'
                        """)
                .param("sourceId", sourceId)
                .param("failureKey", failureKey(location))
                .update();
    }

    static String failureKey(String location) {
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(location.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    private record FailureRow(String state, int attemptCount, UUID lastIngestionRunId) {}
}
