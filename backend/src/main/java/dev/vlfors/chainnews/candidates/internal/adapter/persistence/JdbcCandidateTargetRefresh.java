package dev.vlfors.chainnews.candidates.internal.adapter.persistence;

import dev.vlfors.chainnews.candidates.internal.application.port.CandidateSearchTelemetry;
import dev.vlfors.chainnews.candidates.targetrefresh.CandidateTargetRefresh;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.Objects;
import java.util.UUID;

/** Joins the caller's transaction. Does not call the model and does not mark a target dirty twice for one group. */
@Repository
class JdbcCandidateTargetRefresh implements CandidateTargetRefresh {
    private final JdbcClient jdbc;
    private final CandidateSearchTelemetry telemetry;

    JdbcCandidateTargetRefresh(JdbcClient jdbc, CandidateSearchTelemetry telemetry) {
        this.jdbc = jdbc;
        this.telemetry = telemetry;
    }

    @Override
    @Transactional
    public Outcome request(UUID targetEventId, long staleTargetGeneration, UUID groupId, UUID correlationId) {
        Objects.requireNonNull(targetEventId, "targetEventId must not be null");
        Objects.requireNonNull(groupId, "groupId must not be null");
        Objects.requireNonNull(correlationId, "correlationId must not be null");
        if (staleTargetGeneration < 0) throw new IllegalArgumentException("staleTargetGeneration must not be negative");
        jdbc.sql("SELECT pg_advisory_xact_lock(:key)")
                .param("key", groupId.getMostSignificantBits())
                .query((row, number) -> Boolean.TRUE)
                .single();
        if (requested(groupId)) return Outcome.DUPLICATE;
        var state = jdbc.sql("""
                SELECT dirty_revision, processed_revision FROM candidate_target_state
                WHERE target_event_id = :targetId FOR UPDATE
                """)
                .param("targetId", targetEventId)
                .query((row, number) -> new long[] {row.getLong("dirty_revision"), row.getLong("processed_revision")})
                .optional();
        var outcome = decide(targetEventId, staleTargetGeneration, state.orElse(null));
        jdbc.sql("""
                INSERT INTO candidate_target_refresh_requests
                    (group_id, target_event_id, stale_target_generation, outcome, correlation_id)
                VALUES (:groupId, :targetId, :generation, :outcome, :correlationId)
                """)
                .param("groupId", groupId)
                .param("targetId", targetEventId)
                .param("generation", staleTargetGeneration)
                .param("outcome", outcome.name())
                .param("correlationId", correlationId)
                .update();
        telemetry.targetRefresh(
                switch (outcome) {
                    case REQUESTED -> "requested";
                    case SKIPPED_ALREADY_DIRTY -> "skipped_already_dirty";
                    case SKIPPED_NEWER_MANIFEST -> "skipped_newer_manifest";
                    case DUPLICATE -> throw new IllegalStateException("duplicate is returned before a new row");
                });
        return outcome;
    }

    private Outcome decide(UUID targetEventId, long staleTargetGeneration, long[] state) {
        if (state != null && state[0] > state[1]) return Outcome.SKIPPED_ALREADY_DIRTY;
        if (newerManifest(targetEventId, staleTargetGeneration)) return Outcome.SKIPPED_NEWER_MANIFEST;
        if (state == null) {
            jdbc.sql("""
                    INSERT INTO candidate_target_state (target_event_id, dirty_revision, processed_revision)
                    VALUES (:targetId, 1, 0)
                    """).param("targetId", targetEventId).update();
        } else {
            jdbc.sql("""
                    UPDATE candidate_target_state SET
                        dirty_revision = dirty_revision + 1,
                        next_attempt_at = CURRENT_TIMESTAMP,
                        updated_at = CURRENT_TIMESTAMP
                    WHERE target_event_id = :targetId
                    """).param("targetId", targetEventId).update();
        }
        return Outcome.REQUESTED;
    }

    private boolean requested(UUID groupId) {
        return jdbc.sql("SELECT 1 FROM candidate_target_refresh_requests WHERE group_id = :groupId")
                .param("groupId", groupId)
                .query(Integer.class)
                .optional()
                .isPresent();
    }

    /** {@code target_generation} is global. Only a later manifest of this target counts. */
    private boolean newerManifest(UUID targetEventId, long staleTargetGeneration) {
        return jdbc.sql("""
                SELECT 1 FROM candidate_search_runs
                WHERE target_event_id = :targetId AND target_generation > :generation
                LIMIT 1
                """)
                .param("targetId", targetEventId)
                .param("generation", staleTargetGeneration)
                .query(Integer.class)
                .optional()
                .isPresent();
    }
}
