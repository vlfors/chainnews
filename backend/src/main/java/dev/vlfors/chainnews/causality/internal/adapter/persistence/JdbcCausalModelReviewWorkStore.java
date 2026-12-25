package dev.vlfors.chainnews.causality.internal.adapter.persistence;

import dev.vlfors.chainnews.causality.internal.application.analysis.ModelReviewRequest;
import dev.vlfors.chainnews.causality.internal.application.analysis.PendingModelReview;
import dev.vlfors.chainnews.causality.internal.application.port.CausalModelReviewWorkStore;
import dev.vlfors.chainnews.causality.internal.domain.CausalModelReview;
import dev.vlfors.chainnews.causality.internal.domain.CausalModelTier;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** PostgreSQL lease queue; a stale lease is safely available for a later worker. */
@Repository
class JdbcCausalModelReviewWorkStore implements CausalModelReviewWorkStore {
    private final JdbcClient jdbc;
    private final ObjectMapper objectMapper;

    JdbcCausalModelReviewWorkStore(JdbcClient jdbc, ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
    }

    @Override
    public Optional<PendingModelReview> claim(Instant now, Duration lease) {
        return claim(now, lease, Integer.MAX_VALUE, Integer.MAX_VALUE);
    }

    @Override
    public Optional<PendingModelReview> claim(Instant now, Duration lease, int terraMaxInflight, int solMaxInflight) {
        if (terraMaxInflight <= 0 || solMaxInflight <= 0) {
            throw new IllegalArgumentException("review inflight limits must be positive");
        }
        var claimedItem = jdbc.sql("""
                WITH guard AS (
                    SELECT pg_advisory_xact_lock(hashtext('chainnews-review-claim-v1'))
                ), inflight AS (
                    SELECT COUNT(*) FILTER (WHERE request.next_tier = 'TERRA') AS terra,
                           COUNT(*) FILTER (WHERE request.next_tier = 'SOL') AS sol
                    FROM causal_model_review_work work
                    JOIN causal_model_review_requests request ON request.request_id = work.request_id
                    CROSS JOIN guard
                    WHERE work.status = 'CLAIMED' AND work.claimed_until >= :now
                ), last_served AS (
                    SELECT request.next_tier, request.target_event_id, MAX(attempt.claimed_at) AS claimed_at
                    FROM causal_model_review_claim_attempts attempt
                    JOIN causal_model_review_requests request ON request.request_id = attempt.request_id
                    GROUP BY request.next_tier, request.target_event_id
                ), fair AS (
                    SELECT work.request_id, work.available_at, request.target_event_id,
                        request.admission_priority, last_served.claimed_at AS target_last_claimed_at,
                        ROW_NUMBER() OVER (
                            PARTITION BY request.next_tier, request.target_event_id
                            ORDER BY request.admission_priority DESC, work.available_at, work.request_id
                        ) AS target_position
                    FROM causal_model_review_work work
                    JOIN causal_model_review_requests request ON request.request_id = work.request_id
                    CROSS JOIN inflight
                    LEFT JOIN last_served ON last_served.next_tier = request.next_tier
                        AND last_served.target_event_id = request.target_event_id
                    WHERE ((work.status = 'PENDING' AND work.available_at <= :now)
                       OR (work.status = 'CLAIMED' AND work.claimed_until < :now))
                      AND ((request.next_tier = 'TERRA' AND inflight.terra < :terraLimit)
                        OR (request.next_tier = 'SOL' AND inflight.sol < :solLimit))
                ), picked AS (
                    SELECT work.request_id, work.status AS previous_status
                    FROM causal_model_review_work work
                    JOIN fair ON fair.request_id = work.request_id
                    ORDER BY fair.admission_priority DESC, fair.target_position,
                        fair.target_last_claimed_at NULLS FIRST, fair.available_at,
                        fair.target_event_id, work.request_id
                    FOR UPDATE OF work SKIP LOCKED
                    LIMIT 1
                ), claimed AS (
                    UPDATE causal_model_review_work work
                    SET status = 'CLAIMED', attempt_count = attempt_count + 1, claimed_until = :until,
                        updated_at = :now
                    FROM picked
                    WHERE work.request_id = picked.request_id
                    RETURNING work.request_id, work.attempt_count, work.claimed_until
                ), audited AS (
                    INSERT INTO causal_model_review_claim_attempts (
                        claim_attempt_id, request_id, attempt_number, parent_claim_attempt_id,
                        claim_reason, claimed_at, lease_until
                    )
                    SELECT (
                        substr(md5('review-claim-v1|' || claimed.request_id::text || '|' ||
                            claimed.attempt_count::text), 1, 8) || '-' ||
                        substr(md5('review-claim-v1|' || claimed.request_id::text || '|' ||
                            claimed.attempt_count::text), 9, 4) || '-4' ||
                        substr(md5('review-claim-v1|' || claimed.request_id::text || '|' ||
                            claimed.attempt_count::text), 13, 3) || '-8' ||
                        substr(md5('review-claim-v1|' || claimed.request_id::text || '|' ||
                            claimed.attempt_count::text), 16, 3) || '-' ||
                        substr(md5('review-claim-v1|' || claimed.request_id::text || '|' ||
                            claimed.attempt_count::text), 19, 12)
                    )::uuid,
                    claimed.request_id, claimed.attempt_count,
                    (SELECT prior.claim_attempt_id FROM causal_model_review_claim_attempts prior
                     WHERE prior.request_id = claimed.request_id
                     ORDER BY prior.attempt_number DESC LIMIT 1),
                    CASE picked.previous_status WHEN 'CLAIMED' THEN 'LEASE_RECOVERY' ELSE 'PENDING' END,
                    :now, claimed.claimed_until
                    FROM claimed JOIN picked USING (request_id)
                    RETURNING request_id
                )
                SELECT request.request_id, request.decision_id, request.hypothesis_id, request.analysis_id,
                    request.candidate_id, request.source_event_id, request.target_event_id, request.previous_review_id,
                    request.input_fingerprint, request.next_tier, request.escalation_reason_codes::text AS reasons,
                    request.verification_report::text AS report, review.result::text AS previous_review,
                    request.requested_at, request.correlation_id, request.causation_id, claimed.attempt_count
                FROM claimed
                JOIN audited ON audited.request_id = claimed.request_id
                JOIN causal_model_review_requests request ON request.request_id = claimed.request_id
                LEFT JOIN causal_model_reviews review ON review.review_id = request.previous_review_id
                """)
                .param("now", utc(now))
                .param("until", utc(now.plus(lease)))
                .param("terraLimit", terraMaxInflight)
                .param("solLimit", solMaxInflight)
                .query((row, n) -> {
                    var request = new ModelReviewRequest(
                            row.getObject("request_id", UUID.class),
                            row.getObject("decision_id", UUID.class),
                            row.getObject("hypothesis_id", UUID.class),
                            row.getObject("analysis_id", UUID.class),
                            row.getObject("candidate_id", UUID.class),
                            row.getObject("source_event_id", UUID.class),
                            row.getObject("target_event_id", UUID.class),
                            row.getObject("previous_review_id", UUID.class),
                            row.getString("input_fingerprint"),
                            CausalModelTier.valueOf(row.getString("next_tier")),
                            objectMapper.readValue(row.getString("reasons"), new TypeReference<List<String>>() {}),
                            row.getObject("requested_at", OffsetDateTime.class).toInstant(),
                            row.getObject("correlation_id", UUID.class),
                            row.getObject("causation_id", UUID.class));
                    var previous = row.getString("previous_review");
                    return new PendingModelReview(
                            request,
                            row.getString("report"),
                            row.getInt("attempt_count"),
                            previous == null ? null : objectMapper.readValue(previous, CausalModelReview.class));
                })
                .optional();
        claimedItem.ifPresent(item -> recordTransition(
                item.requestId(), "CLAIMED", item.attemptCount() > 1 ? "LEASE_OR_RETRY_CLAIM" : "READY_CLAIM", now));
        return claimedItem;
    }

    @Override
    public void complete(UUID requestId, Instant completedAt) {
        var updated = jdbc.sql("""
                UPDATE causal_model_review_work
                SET status = 'COMPLETED', claimed_until = NULL, completed_at = :completedAt, updated_at = :completedAt
                WHERE request_id = :requestId AND status = 'CLAIMED'
                """)
                .param("requestId", requestId)
                .param("completedAt", utc(completedAt))
                .update();
        if (updated == 1) recordTransition(requestId, "COMPLETED", "REVIEW_COMPLETED", completedAt);
    }

    @Override
    public void completeTechnical(UUID requestId, Instant completedAt, String errorCode, Instant nextRedriveAt) {
        var stale = errorCode != null && errorCode.startsWith("STALE_");
        var updated = jdbc.sql("""
                UPDATE causal_model_review_work SET status=:status, claimed_until=NULL, completed_at=:at,
                    last_error_code=:code, next_redrive_at=:redrive, updated_at=:at WHERE request_id=:id AND status='CLAIMED'
                """)
                .param("id", requestId)
                .param("status", stale ? "SUPERSEDED" : "COMPLETED")
                .param("at", utc(completedAt))
                .param("code", errorCode)
                .param("redrive", nextRedriveAt == null ? null : utc(nextRedriveAt))
                .update();
        if (updated == 1) recordTransition(requestId, stale ? "SUPERSEDED" : "FAILED", errorCode, completedAt);
    }

    @Override
    public void retry(UUID requestId, Instant availableAt, String errorCode) {
        var updated = jdbc.sql("""
                UPDATE causal_model_review_work
                SET status = 'PENDING', claimed_until = NULL, available_at = :availableAt,
                    last_error_code = :errorCode, updated_at = :availableAt
                WHERE request_id = :requestId AND status = 'CLAIMED'
                """)
                .param("requestId", requestId)
                .param("availableAt", utc(availableAt))
                .param("errorCode", errorCode)
                .update();
        if (updated == 1) recordTransition(requestId, "RETRY", errorCode, availableAt);
    }

    @Override
    public int blockForBudget(Instant now) {
        var ids = jdbc.sql("""
                UPDATE causal_model_review_work
                SET status = 'BUDGET_BLOCKED', claimed_until = NULL, updated_at = :now,
                    last_error_code = 'BUDGET_BLOCKED'
                WHERE status = 'PENDING'
                RETURNING request_id
                """).param("now", utc(now)).query(UUID.class).list();
        ids.forEach(id -> recordTransition(id, "BUDGET_BLOCKED", "DAILY_BUDGET_EXHAUSTED", now));
        return ids.size();
    }

    @Override
    public boolean blockClaimForBudget(UUID requestId, Instant now) {
        var updated = jdbc.sql("""
                UPDATE causal_model_review_work
                SET status = 'BUDGET_BLOCKED', claimed_until = NULL, updated_at = :now,
                    last_error_code = 'BUDGET_BLOCKED'
                WHERE request_id = :requestId AND status = 'CLAIMED'
                """)
                .param("requestId", requestId)
                .param("now", utc(now))
                .update();
        if (updated == 1) recordTransition(requestId, "BUDGET_BLOCKED", "DAILY_BUDGET_EXHAUSTED", now);
        return updated == 1;
    }

    @Override
    public int beginProviderAttempt(UUID requestId, Instant now) {
        return jdbc.sql("""
                UPDATE causal_model_review_work
                SET provider_attempt_count = provider_attempt_count + 1, updated_at = :now
                WHERE request_id = :requestId AND status = 'CLAIMED'
                RETURNING provider_attempt_count
                """)
                .param("requestId", requestId)
                .param("now", utc(now))
                .query(Integer.class)
                .optional()
                .orElseThrow(() -> new IllegalStateException("review work is no longer claimed: " + requestId));
    }

    @Override
    public void cancelProviderAttemptForBudget(UUID requestId, Instant now) {
        jdbc.sql("""
                UPDATE causal_model_review_work
                SET provider_attempt_count=GREATEST(provider_attempt_count-1,0),updated_at=:now
                WHERE request_id=:requestId AND status='CLAIMED'
                """).param("requestId", requestId).param("now", utc(now)).update();
    }

    @Override
    public int resumeBudgetBlocked(Instant now) {
        var ids = jdbc.sql("""
                UPDATE causal_model_review_work
                SET status = 'PENDING', updated_at = :now, last_error_code = NULL
                WHERE status = 'BUDGET_BLOCKED'
                RETURNING request_id
                """).param("now", utc(now)).query(UUID.class).list();
        ids.forEach(id -> recordTransition(id, "READY", "BUDGET_AVAILABLE", now));
        return ids.size();
    }

    private void recordTransition(UUID requestId, String state, String reason, Instant at) {
        jdbc.sql("""
                WITH next AS (
                    SELECT COALESCE(MAX(transition_version), 0) + 1 AS version
                    FROM causal_model_review_scheduling_transitions WHERE request_id = :requestId
                ), inserted AS (
                    INSERT INTO causal_model_review_scheduling_transitions (
                        request_id, transition_version, state, reason_code, transitioned_at
                    ) SELECT :requestId, version, :state, :reason, :at FROM next
                    RETURNING transition_version
                )
                INSERT INTO causal_model_review_scheduling_current (
                    request_id, transition_version, state, reason_code, updated_at
                ) SELECT :requestId, transition_version, :state, :reason, :at FROM inserted
                ON CONFLICT (request_id) DO UPDATE SET transition_version = EXCLUDED.transition_version,
                    state = EXCLUDED.state, reason_code = EXCLUDED.reason_code, updated_at = EXCLUDED.updated_at
                """)
                .param("requestId", requestId)
                .param("state", state)
                .param("reason", reason == null || reason.isBlank() ? "UNSPECIFIED" : reason)
                .param("at", utc(at))
                .update();
    }

    @Override
    public boolean redriveTechnical(Instant now, int maxRedriveGenerations) {
        return jdbc.sql("""
                WITH due AS (SELECT w.request_id FROM causal_model_review_work w
                    JOIN causal_model_review_requests due_request ON due_request.request_id=w.request_id
                    WHERE w.status='COMPLETED' AND w.next_redrive_at <= :now
                    AND NOT due_request.recall_audit
                    AND due_request.review_generation <= :max ORDER BY w.next_redrive_at, w.request_id
                    FOR UPDATE SKIP LOCKED LIMIT 1), marked AS (UPDATE causal_model_review_work w SET status='REDRIVEN',
                    next_redrive_at=NULL, redrive_count=w.redrive_count+1, updated_at=:now FROM due
                    WHERE w.request_id=due.request_id RETURNING w.request_id, w.redrive_count), copied AS (
                    INSERT INTO causal_model_review_requests (request_id, decision_id, hypothesis_id, analysis_id, candidate_id,
                        source_event_id, target_event_id, previous_review_id, input_fingerprint, next_tier,
                        escalation_reason_codes, verification_report, status, requested_at, review_generation,
                        redrive_of_request_id, correlation_id, causation_id, admission_outcome,
                        admission_priority, admission_policy_version, recall_audit)
                    SELECT (substr(md5(random()::text || clock_timestamp()::text),1,8)||'-'||substr(md5(random()::text),1,4)||
                        '-4'||substr(md5(random()::text),1,3)||'-8'||substr(md5(random()::text),1,3)||'-'||
                        substr(md5(random()::text),1,12))::uuid, r.decision_id, r.hypothesis_id, r.analysis_id, r.candidate_id,
                        r.source_event_id, r.target_event_id, r.previous_review_id,
                        md5(r.input_fingerprint || ':redrive:' || m.redrive_count::text) ||
                        md5('chainnews:' || r.input_fingerprint || ':' || m.redrive_count::text), r.next_tier,
                        r.escalation_reason_codes, r.verification_report, 'PENDING', :now, r.review_generation+1, r.request_id
                        , r.correlation_id, r.request_id, r.admission_outcome, r.admission_priority,
                        r.admission_policy_version, r.recall_audit
                    FROM marked m JOIN causal_model_review_requests r ON r.request_id=m.request_id RETURNING request_id)
                SELECT count(*) FROM copied
                """)
                        .param("now", utc(now))
                        .param("max", maxRedriveGenerations)
                        .query(Long.class)
                        .single()
                == 1;
    }

    @Override
    public int scheduleRedrive(String errorCode, UUID requestId, Instant at, int limit, int maxRedriveGenerations) {
        return jdbc.sql("""
                UPDATE causal_model_review_work w SET next_redrive_at = :at, updated_at = :at
                WHERE w.request_id IN (
                    SELECT candidate.request_id FROM causal_model_review_work candidate
                    JOIN causal_model_review_requests r ON r.request_id = candidate.request_id
                    WHERE candidate.status = 'COMPLETED' AND candidate.last_error_code = :code
                      AND NOT r.recall_audit
                      AND candidate.next_redrive_at IS NULL AND r.review_generation <= :max
                      AND (CAST(:requestId AS UUID) IS NULL OR candidate.request_id = CAST(:requestId AS UUID))
                    ORDER BY candidate.completed_at, candidate.request_id
                    FOR UPDATE OF candidate SKIP LOCKED LIMIT :limit)
                """)
                .param("at", utc(at))
                .param("code", errorCode)
                .param("max", maxRedriveGenerations)
                .param("requestId", requestId)
                .param("limit", limit)
                .update();
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }
}
