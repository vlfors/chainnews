package dev.vlfors.chainnews.events.internal.adapter.persistence;

import dev.vlfors.chainnews.events.internal.application.port.ResolutionRetrievalRetries;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.ZoneOffset;
import java.util.Objects;
import java.util.UUID;

@Repository
public class JdbcResolutionRetrievalRetries implements ResolutionRetrievalRetries {

    private final JdbcClient jdbc;
    private final Clock clock;

    public JdbcResolutionRetrievalRetries(JdbcClient jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    @Override
    @Transactional
    public Schedule failed(UUID mentionId, String processingVersion, String reason) {
        Objects.requireNonNull(mentionId, "mentionId must not be null");
        if (processingVersion == null || processingVersion.isBlank()) {
            throw new IllegalArgumentException("processingVersion must not be blank");
        }
        if (reason == null || reason.isBlank()) {
            throw new IllegalArgumentException("reason must not be blank");
        }
        var now = clock.instant().atOffset(ZoneOffset.UTC);
        return jdbc.sql("""
                        INSERT INTO event_resolution_retrieval_retries (
                            mention_id, processing_version, attempt_count, max_attempts,
                            next_attempt_at, last_reason, status
                        ) VALUES (
                            :mentionId, :processingVersion, 1, :maxAttempts,
                            :nextAttemptAt, :reason, 'PENDING'
                        )
                        ON CONFLICT (mention_id) DO UPDATE SET
                            processing_version = EXCLUDED.processing_version,
                            attempt_count = event_resolution_retrieval_retries.attempt_count + 1,
                            last_reason = EXCLUDED.last_reason,
                            status = CASE
                                WHEN event_resolution_retrieval_retries.status = 'EXHAUSTED'
                                  OR event_resolution_retrieval_retries.attempt_count + 1
                                      >= event_resolution_retrieval_retries.max_attempts
                                THEN 'EXHAUSTED'
                                ELSE 'PENDING'
                            END,
                            next_attempt_at = CASE
                                WHEN event_resolution_retrieval_retries.status = 'EXHAUSTED'
                                  OR event_resolution_retrieval_retries.attempt_count + 1
                                      >= event_resolution_retrieval_retries.max_attempts
                                THEN event_resolution_retrieval_retries.next_attempt_at
                                ELSE CURRENT_TIMESTAMP + (
                                    (event_resolution_retrieval_retries.attempt_count + 1)
                                    * INTERVAL '1 minute'
                                )
                            END,
                            updated_at = CURRENT_TIMESTAMP
                        RETURNING attempt_count, max_attempts, status
                        """)
                .param("mentionId", mentionId)
                .param("processingVersion", processingVersion)
                .param("maxAttempts", DEFAULT_MAX_ATTEMPTS)
                .param("nextAttemptAt", now.plus(Duration.ofMinutes(1)))
                .param("reason", reason)
                .query((row, number) -> new Schedule(
                        row.getInt("attempt_count"),
                        row.getInt("max_attempts"),
                        "EXHAUSTED".equals(row.getString("status"))))
                .single();
    }

    @Override
    @Transactional
    public void resolved(UUID mentionId) {
        Objects.requireNonNull(mentionId, "mentionId must not be null");
        jdbc.sql("""
                        UPDATE event_resolution_retrieval_retries
                        SET status = 'RESOLVED',
                            updated_at = CURRENT_TIMESTAMP
                        WHERE mention_id = :mentionId
                          AND status <> 'RESOLVED'
                        """).param("mentionId", mentionId).update();
    }
}
