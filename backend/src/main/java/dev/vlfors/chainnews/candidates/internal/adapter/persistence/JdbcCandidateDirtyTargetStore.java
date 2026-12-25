package dev.vlfors.chainnews.candidates.internal.adapter.persistence;

import dev.vlfors.chainnews.candidates.internal.application.port.CandidateDirtyTargetStore;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

@Repository
class JdbcCandidateDirtyTargetStore implements CandidateDirtyTargetStore {
    private final JdbcClient jdbc;

    JdbcCandidateDirtyTargetStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    @Transactional
    public List<DirtyTarget> claim(int limit) {
        return jdbc.sql("""
                WITH claimed AS (
                    SELECT target_event_id
                    FROM candidate_target_state
                    WHERE dirty_revision > processed_revision
                      AND dirty_not_before <= CURRENT_TIMESTAMP
                      AND next_attempt_at <= CURRENT_TIMESTAMP
                    ORDER BY next_attempt_at, target_event_id
                    FOR UPDATE SKIP LOCKED LIMIT :limit
                )
                UPDATE candidate_target_state state
                SET claimed_revision = state.dirty_revision,
                    next_attempt_at = CURRENT_TIMESTAMP + INTERVAL '5 minutes'
                FROM claimed
                WHERE state.target_event_id = claimed.target_event_id
                RETURNING state.target_event_id, state.dirty_revision, state.attempt_count
                """)
                .param("limit", limit)
                .query((row, number) -> new DirtyTarget(
                        row.getObject("target_event_id", UUID.class),
                        row.getLong("dirty_revision"),
                        row.getInt("attempt_count")))
                .list();
    }

    @Override
    public void processed(UUID targetEventId, long capturedRevision, long configGeneration, String configFingerprint) {
        jdbc.sql("""
                UPDATE candidate_target_state SET
                    processed_revision = GREATEST(processed_revision, :revision),
                    applied_config_generation = :generation,
                    applied_config_fingerprint = :fingerprint,
                    attempt_count = 0, last_error_code = NULL,
                    claimed_revision = NULL,
                    next_attempt_at = CURRENT_TIMESTAMP, updated_at = CURRENT_TIMESTAMP
                WHERE target_event_id = :targetId AND dirty_revision >= :revision
                """)
                .param("revision", capturedRevision)
                .param("generation", configGeneration)
                .param("fingerprint", configFingerprint)
                .param("targetId", targetEventId)
                .update();
    }

    @Override
    public void failed(UUID targetEventId, long capturedRevision, String errorCode) {
        jdbc.sql("""
                UPDATE candidate_target_state SET attempt_count = attempt_count + 1,
                    claimed_revision = NULL,
                    next_attempt_at = CURRENT_TIMESTAMP + (:delaySeconds * INTERVAL '1 second'),
                    last_error_code = :errorCode, updated_at = CURRENT_TIMESTAMP
                WHERE target_event_id = :targetId AND dirty_revision >= :revision
                """)
                .param("delaySeconds", Duration.ofMinutes(1).toSeconds())
                .param("errorCode", errorCode)
                .param("targetId", targetEventId)
                .param("revision", capturedRevision)
                .update();
    }

    @Override
    public void terminal(UUID targetEventId, long capturedRevision, String errorCode) {
        jdbc.sql("""
                UPDATE candidate_target_state SET
                    processed_revision = :revision,
                    attempt_count = CASE WHEN dirty_revision = :revision THEN attempt_count + 1 ELSE 0 END,
                    last_error_code = CASE WHEN dirty_revision = :revision THEN :errorCode ELSE NULL END,
                    claimed_revision = NULL,
                    next_attempt_at = CURRENT_TIMESTAMP,
                    updated_at = CURRENT_TIMESTAMP
                WHERE target_event_id = :targetId
                  AND dirty_revision >= :revision
                  AND processed_revision < :revision
                """)
                .param("errorCode", trim(errorCode))
                .param("targetId", targetEventId)
                .param("revision", capturedRevision)
                .update();
    }

    @Override
    public boolean redrive(UUID targetEventId) {
        return jdbc.sql("""
                UPDATE candidate_target_state SET
                    dirty_revision = dirty_revision + 1,
                    attempt_count = 0,
                    last_error_code = NULL,
                    claimed_revision = NULL,
                    dirty_not_before = CURRENT_TIMESTAMP,
                    next_attempt_at = CURRENT_TIMESTAMP,
                    updated_at = CURRENT_TIMESTAMP
                WHERE target_event_id = :targetId
                  AND dirty_revision = processed_revision
                  AND last_error_code IS NOT NULL
                """).param("targetId", targetEventId).update() == 1;
    }

    private static String trim(String code) {
        if (code == null || code.isBlank()) return "UNCLASSIFIED";
        return code.length() <= 64 ? code : code.substring(0, 64);
    }

    @Override
    public void release(UUID targetEventId, long capturedRevision) {
        jdbc.sql("""
                UPDATE candidate_target_state SET claimed_revision = NULL,
                    next_attempt_at = CURRENT_TIMESTAMP,
                    updated_at = CURRENT_TIMESTAMP
                WHERE target_event_id = :targetId
                  AND dirty_revision >= :revision
                  AND dirty_revision > processed_revision
                """)
                .param("targetId", targetEventId)
                .param("revision", capturedRevision)
                .update();
    }

    @Override
    public void sweepUnapplied(String configFingerprint, int batchSize) {
        int updated;
        do {
            updated = jdbc.sql("""
                    WITH due AS (
                        SELECT target_event_id
                        FROM candidate_target_state
                        WHERE dirty_revision = processed_revision
                          AND applied_config_fingerprint IS DISTINCT FROM :fingerprint
                        ORDER BY target_event_id
                        LIMIT :batchSize
                    )
                    UPDATE candidate_target_state state
                    SET dirty_revision = state.dirty_revision + 1,
                        dirty_not_before = CURRENT_TIMESTAMP,
                        next_attempt_at = CURRENT_TIMESTAMP,
                        updated_at = CURRENT_TIMESTAMP
                    FROM due
                    WHERE state.target_event_id = due.target_event_id
                    """)
                    .param("fingerprint", configFingerprint)
                    .param("batchSize", batchSize)
                    .update();
        } while (updated > 0);
    }
}
