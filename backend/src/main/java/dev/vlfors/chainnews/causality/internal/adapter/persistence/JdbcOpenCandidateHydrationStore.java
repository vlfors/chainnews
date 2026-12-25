package dev.vlfors.chainnews.causality.internal.adapter.persistence;

import dev.vlfors.chainnews.causality.internal.application.port.OpenCandidateHydrationStore;
import dev.vlfors.chainnews.events.causalendpoints.CausalEndpointReference;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

@Repository
class JdbcOpenCandidateHydrationStore implements OpenCandidateHydrationStore {
    private final JdbcClient jdbc;
    private final ObjectMapper json;

    JdbcOpenCandidateHydrationStore(JdbcClient jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Override
    @Transactional
    public Optional<ClaimedCandidate> claim(Instant now, Duration lease) {
        var at = OffsetDateTime.ofInstant(now, ZoneOffset.UTC);
        return jdbc.sql("""
                WITH picked AS (
                    SELECT candidate_id
                    FROM causal_open_candidate_intake
                    WHERE status='ACTIVE'
                      AND ((processing_state='AWAITING_ENDPOINT_SNAPSHOT' AND available_at <= :now)
                        OR (processing_state='HYDRATING' AND claimed_until < :now))
                    ORDER BY available_at, updated_at, candidate_id
                    FOR UPDATE SKIP LOCKED
                    LIMIT 1
                ), claimed AS (
                    UPDATE causal_open_candidate_intake intake
                    SET processing_state='HYDRATING', attempt_count=attempt_count + 1,
                        claimed_until=:until, last_error_code=NULL, updated_at=:now
                    FROM picked WHERE intake.candidate_id=picked.candidate_id
                    RETURNING intake.candidate_id, intake.proposition_id,
                        intake.source_endpoint::text AS source_endpoint,
                        intake.target_endpoint::text AS target_endpoint,
                        intake.lifecycle_version, intake.discovery_channel, intake.attempt_count
                )
                SELECT * FROM claimed
                """)
                .param("now", at)
                .param("until", OffsetDateTime.ofInstant(now.plus(lease), ZoneOffset.UTC))
                .query((row, number) -> new ClaimedCandidate(
                        row.getObject("candidate_id", UUID.class),
                        row.getObject("proposition_id", UUID.class),
                        json.readValue(row.getString("source_endpoint"), CausalEndpointReference.class),
                        json.readValue(row.getString("target_endpoint"), CausalEndpointReference.class),
                        row.getLong("lifecycle_version"),
                        row.getString("discovery_channel"),
                        row.getInt("attempt_count")))
                .optional();
    }

    @Override
    public void complete(ClaimedCandidate candidate, UUID hypothesisId, Instant completedAt) {
        var updated = jdbc.sql("""
                UPDATE causal_open_candidate_intake
                SET processing_state='REGISTERED', hypothesis_id=:hypothesis, claimed_until=NULL,
                    completed_at=:at, last_error_code=NULL, updated_at=:at
                WHERE candidate_id=:candidate AND lifecycle_version=:version AND processing_state='HYDRATING'
                """)
                .param("hypothesis", hypothesisId)
                .param("at", OffsetDateTime.ofInstant(completedAt, ZoneOffset.UTC))
                .param("candidate", candidate.candidateId())
                .param("version", candidate.lifecycleVersion())
                .update();
        if (updated != 1) throw new IllegalStateException("open candidate hydration lease is stale");
    }

    @Override
    public void fail(ClaimedCandidate candidate, String errorCode, Instant now, Duration retryDelay, int maxAttempts) {
        jdbc.sql("""
                UPDATE causal_open_candidate_intake
                SET processing_state=CASE WHEN attempt_count >= :maxAttempts THEN 'FAILED'
                                          ELSE 'AWAITING_ENDPOINT_SNAPSHOT' END,
                    available_at=:available, claimed_until=NULL, last_error_code=:error, updated_at=:now
                WHERE candidate_id=:candidate AND lifecycle_version=:version AND processing_state='HYDRATING'
                """)
                .param("maxAttempts", maxAttempts)
                .param("available", OffsetDateTime.ofInstant(now.plus(retryDelay), ZoneOffset.UTC))
                .param("error", errorCode)
                .param("now", OffsetDateTime.ofInstant(now, ZoneOffset.UTC))
                .param("candidate", candidate.candidateId())
                .param("version", candidate.lifecycleVersion())
                .update();
    }
}
