package dev.vlfors.chainnews.causality.internal.adapter.persistence;

import dev.vlfors.chainnews.causality.causalpaths.CausalPathCompleted;
import dev.vlfors.chainnews.causality.causalpaths.CausalPathProgress;
import dev.vlfors.chainnews.causality.causalpaths.CausalPathRequest;
import dev.vlfors.chainnews.causality.internal.application.port.CausalPathCompletionPublisher;
import dev.vlfors.chainnews.causality.internal.application.port.CausalPathWorkStore;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.sql.Types;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
class JdbcCausalPathWorkStore implements CausalPathWorkStore {
    private final JdbcClient jdbc;
    private final ObjectMapper json;
    private final CausalPathCompletionPublisher publisher;

    JdbcCausalPathWorkStore(JdbcClient jdbc, ObjectMapper json, CausalPathCompletionPublisher publisher) {
        this.jdbc = jdbc;
        this.json = json;
        this.publisher = publisher;
    }

    @Override
    @Transactional
    public boolean enqueue(UUID jobId, CausalPathRequest request, Instant now) {
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended('causal-path-endpoints:' || :key, 0))")
                .param(
                        "key",
                        request.source().eventId() + ">" + request.target().eventId())
                .query((row, number) -> Boolean.TRUE)
                .single();
        return jdbc.sql("""
                INSERT INTO causal_path_jobs(job_id,run_id,source_event_id,source_facts_version,
                    source_membership_version,target_event_id,target_facts_version,target_membership_version,
                    material_fingerprint,path_version,request,status,available_at,correlation_id,causation_id,created_at,updated_at)
                VALUES (:job,:run,:source,:sourceFacts,:sourceMembership,:target,:targetFacts,:targetMembership,
                    :fingerprint,(SELECT coalesce(max(path_version),0)+1 FROM causal_path_jobs
                        WHERE source_event_id=:source AND target_event_id=:target),
                    CAST(:request AS JSONB),'READY',:at,:correlation,:causation,:at,:at)
                ON CONFLICT (source_event_id,target_event_id,material_fingerprint) DO NOTHING
                """)
                        .param("job", jobId)
                        .param("run", request.runId())
                        .param("source", request.source().eventId())
                        .param("sourceFacts", request.source().factsVersion())
                        .param("sourceMembership", request.source().membershipVersion())
                        .param("target", request.target().eventId())
                        .param("targetFacts", request.target().factsVersion())
                        .param("targetMembership", request.target().membershipVersion())
                        .param("fingerprint", request.materialFingerprint())
                        .param("request", json.writeValueAsString(request))
                        .param("correlation", request.correlationId())
                        .param("causation", request.causationId())
                        .param("at", utc(now))
                        .update()
                == 1;
    }

    @Override
    @Transactional
    public Optional<PlanningClaim> claimPlanning(Instant now, Duration lease) {
        var token = UUID.randomUUID();
        return jdbc.sql("""
                WITH picked AS (
                    SELECT job_id FROM causal_path_jobs
                    WHERE (status='READY' AND available_at <= :now)
                       OR (status='PLANNING' AND claimed_until < :now)
                    ORDER BY available_at,created_at FOR UPDATE SKIP LOCKED LIMIT 1
                ), claimed AS (
                    UPDATE causal_path_jobs job SET status='PLANNING',attempt_count=attempt_count+1,
                        claimed_until=:until,claim_token=:token,last_error_code=NULL,updated_at=:now
                    FROM picked WHERE job.job_id=picked.job_id
                    RETURNING job.job_id,job.claim_token,job.attempt_count,job.request::text AS request)
                SELECT * FROM claimed
                """)
                .param("now", utc(now))
                .param("until", utc(now.plus(lease)))
                .param("token", token)
                .query((row, number) -> new PlanningClaim(
                        row.getObject("job_id", UUID.class),
                        row.getObject("claim_token", UUID.class),
                        row.getInt("attempt_count"),
                        json.readValue(row.getString("request"), CausalPathRequest.class)))
                .optional();
    }

    @Override
    @Transactional
    public void savePlan(PlanningClaim claim, List<PathAlternative> alternatives, Instant now) {
        requirePlanningLease(claim.jobId(), claim.claimToken());
        var ordered = alternatives.stream()
                .sorted(Comparator.comparingInt(PathAlternative::rank)
                        .thenComparing(PathAlternative::materialFingerprint))
                .limit(MAX_PATH_ALTERNATIVES)
                .toList();
        for (int index = 0; index < ordered.size(); index++) {
            var alternative = ordered.get(index);
            var alternativeIndex = index + 1;
            jdbc.sql("""
                    INSERT INTO causal_path_alternatives(job_id,alternative_index,retrieval_rank,
                        material_fingerprint,event_ids,created_at)
                    VALUES (:job,:index,:rank,:fingerprint,:events,:at)
                    """)
                    .param("job", claim.jobId())
                    .param("index", alternativeIndex)
                    .param("rank", alternative.rank())
                    .param("fingerprint", alternative.materialFingerprint())
                    .param("events", alternative.eventIds().toArray(UUID[]::new), Types.ARRAY)
                    .param("at", utc(now))
                    .update();
            for (var leg : alternative.legs()) {
                jdbc.sql("""
                        INSERT INTO causal_path_leg_work(material_fingerprint,cause_event_id,effect_event_id,
                            candidate_id,status,available_at,created_at,updated_at)
                        VALUES (:fingerprint,:cause,:effect,:candidate,'READY',:at,:at,:at)
                        ON CONFLICT (material_fingerprint) DO NOTHING
                        """)
                        .param("fingerprint", leg.materialFingerprint())
                        .param("cause", leg.causeEventId())
                        .param("effect", leg.effectEventId())
                        .param("candidate", leg.candidateId())
                        .param("at", utc(now))
                        .update();
                jdbc.sql("""
                        INSERT INTO causal_path_alternative_legs(job_id,alternative_index,position,leg_material_fingerprint)
                        VALUES (:job,:index,:position,:fingerprint)
                        """)
                        .param("job", claim.jobId())
                        .param("index", alternativeIndex)
                        .param("position", leg.position())
                        .param("fingerprint", leg.materialFingerprint())
                        .update();
            }
        }
        jdbc.sql("""
                UPDATE causal_path_jobs SET status=:status,alternative_count=:count,
                    claimed_until=NULL,claim_token=NULL,completed_at=CASE WHEN :count=0 THEN :at ELSE NULL END,
                    last_error_code=CASE WHEN :count=0 THEN 'NO_BOUNDED_ALTERNATIVE' ELSE NULL END,updated_at=:at
                WHERE job_id=:job AND status='PLANNING' AND claim_token=:token
                """)
                .param("status", ordered.isEmpty() ? "NO_PATH" : "REVIEWING")
                .param("count", ordered.size())
                .param("at", utc(now))
                .param("job", claim.jobId())
                .param("token", claim.claimToken())
                .update();
    }

    @Override
    public void failPlanning(PlanningClaim claim, String errorCode, Instant availableAt, int maxAttempts) {
        jdbc.sql("""
                UPDATE causal_path_jobs SET status=CASE WHEN attempt_count >= :max THEN 'TECHNICAL_BLOCKED' ELSE 'READY' END,
                    available_at=:available,claimed_until=NULL,claim_token=NULL,last_error_code=:error,updated_at=:available,
                    completed_at=CASE WHEN attempt_count >= :max THEN :available ELSE NULL END
                WHERE job_id=:job AND status='PLANNING' AND claim_token=:token
                """)
                .param("max", maxAttempts)
                .param("available", utc(availableAt))
                .param("error", errorCode)
                .param("job", claim.jobId())
                .param("token", claim.claimToken())
                .update();
    }

    @Override
    @Transactional
    public Optional<LegClaim> claimLeg(Instant now, Duration lease) {
        var token = UUID.randomUUID();
        return jdbc.sql("""
                WITH eligible AS (
                    SELECT leg.material_fingerprint,count(*) AS paths_covered,min(alternative.retrieval_rank) AS best_rank
                    FROM causal_path_leg_work leg
                    JOIN causal_path_alternative_legs link
                      ON link.leg_material_fingerprint=leg.material_fingerprint
                    JOIN causal_path_alternatives alternative
                      ON alternative.job_id=link.job_id
                     AND alternative.alternative_index=link.alternative_index
                    JOIN causal_path_jobs job ON job.job_id=link.job_id
                    WHERE job.status='REVIEWING'
                      AND ((leg.status='READY' AND leg.available_at <= :now)
                        OR (leg.status='CLAIMED' AND leg.claimed_until < :now))
                      AND NOT EXISTS (
                        SELECT 1 FROM causal_path_alternative_legs blocker_link
                        JOIN causal_path_leg_work blocker
                          ON blocker.material_fingerprint=blocker_link.leg_material_fingerprint
                        WHERE blocker_link.job_id=link.job_id
                          AND blocker_link.alternative_index=link.alternative_index
                          AND blocker.status IN ('REJECTED','UNRESOLVED','FAILED'))
                    GROUP BY leg.material_fingerprint
                ), picked AS (
                    SELECT leg.material_fingerprint FROM causal_path_leg_work leg
                    JOIN eligible ON eligible.material_fingerprint=leg.material_fingerprint
                    ORDER BY eligible.paths_covered DESC,eligible.best_rank,leg.available_at,leg.created_at
                    FOR UPDATE OF leg SKIP LOCKED LIMIT 1
                ), claimed AS (
                    UPDATE causal_path_leg_work leg SET status='CLAIMED',attempt_count=attempt_count+1,
                        claimed_until=:until,claim_token=:token,last_error_code=NULL,updated_at=:now
                    FROM picked WHERE leg.material_fingerprint=picked.material_fingerprint
                    RETURNING leg.*)
                SELECT * FROM claimed
                """)
                .param("now", utc(now))
                .param("until", utc(now.plus(lease)))
                .param("token", token)
                .query((row, number) -> new LegClaim(
                        row.getString("material_fingerprint"),
                        row.getObject("claim_token", UUID.class),
                        row.getInt("attempt_count"),
                        new Leg(
                                1,
                                row.getObject("cause_event_id", UUID.class),
                                row.getObject("effect_event_id", UUID.class),
                                row.getObject("candidate_id", UUID.class),
                                row.getString("material_fingerprint"))))
                .optional();
    }

    @Override
    public void completeLeg(LegClaim claim, LegVerdict verdict, Instant now) {
        var updated = jdbc.sql("""
                UPDATE causal_path_leg_work SET status=:status,review_id=:review,evidence_level=:level,
                    evidence_ids=:evidence,claimed_until=NULL,claim_token=NULL,last_error_code=NULL,
                    updated_at=:at,completed_at=:at
                WHERE material_fingerprint=:fingerprint AND status='CLAIMED' AND claim_token=:token
                """)
                .param("status", verdict.outcome().name().replace("ED", "ED"))
                .param("review", verdict.reviewId())
                .param("level", verdict.evidenceLevel())
                .param("evidence", verdict.evidenceIds().toArray(String[]::new), Types.ARRAY)
                .param("at", utc(now))
                .param("fingerprint", claim.materialFingerprint())
                .param("token", claim.claimToken())
                .update();
        if (updated != 1) throw new IllegalStateException("causal path leg lease is stale");
    }

    @Override
    public void deferLeg(LegClaim claim, String reason, Instant availableAt) {
        jdbc.sql("""
                UPDATE causal_path_leg_work SET status='READY',attempt_count=greatest(0,attempt_count-1),
                    available_at=:available,claimed_until=NULL,claim_token=NULL,last_error_code=:reason,updated_at=:available
                WHERE material_fingerprint=:fingerprint AND status='CLAIMED' AND claim_token=:token
                """)
                .param("available", utc(availableAt))
                .param("reason", bounded(reason))
                .param("fingerprint", claim.materialFingerprint())
                .param("token", claim.claimToken())
                .update();
    }

    @Override
    public void failLeg(LegClaim claim, String errorCode, Instant availableAt, int maxAttempts) {
        jdbc.sql("""
                UPDATE causal_path_leg_work SET status=CASE WHEN attempt_count >= :max THEN 'FAILED' ELSE 'READY' END,
                    available_at=:available,claimed_until=NULL,claim_token=NULL,last_error_code=:error,
                    updated_at=:available,completed_at=CASE WHEN attempt_count >= :max THEN :available ELSE NULL END
                WHERE material_fingerprint=:fingerprint AND status='CLAIMED' AND claim_token=:token
                """)
                .param("max", maxAttempts)
                .param("available", utc(availableAt))
                .param("error", errorCode)
                .param("fingerprint", claim.materialFingerprint())
                .param("token", claim.claimToken())
                .update();
    }

    @Override
    @Transactional
    public Optional<FinalizationClaim> claimFinalization(Instant now, Duration lease) {
        blockTechnicallyUnfinishableJobs(now);
        var token = UUID.randomUUID();
        var header = jdbc.sql("""
                WITH picked AS (
                    SELECT job.job_id FROM causal_path_jobs job
                    WHERE (job.status='REVIEWING' OR (job.status='FINALIZING' AND job.claimed_until < :now))
                      AND NOT EXISTS (
                        SELECT 1 FROM causal_path_alternative_legs link
                        JOIN causal_path_leg_work leg ON leg.material_fingerprint=link.leg_material_fingerprint
                        WHERE link.job_id=job.job_id AND leg.status IN ('READY','CLAIMED')
                          AND NOT EXISTS (
                            SELECT 1 FROM causal_path_alternative_legs blocker_link
                            JOIN causal_path_leg_work blocker
                              ON blocker.material_fingerprint=blocker_link.leg_material_fingerprint
                            WHERE blocker_link.job_id=link.job_id
                              AND blocker_link.alternative_index=link.alternative_index
                              AND blocker.status IN ('REJECTED','UNRESOLVED','FAILED')))
                    ORDER BY job.created_at FOR UPDATE SKIP LOCKED LIMIT 1
                ), claimed AS (
                    UPDATE causal_path_jobs job SET status='FINALIZING',claimed_until=:until,
                        claim_token=:token,updated_at=:now FROM picked WHERE job.job_id=picked.job_id
                    RETURNING job.job_id,job.claim_token,job.path_version,job.request::text AS request)
                SELECT * FROM claimed
                """)
                .param("now", utc(now))
                .param("until", utc(now.plus(lease)))
                .param("token", token)
                .query((row, number) -> new FinalizationHeader(
                        row.getObject("job_id", UUID.class),
                        row.getObject("claim_token", UUID.class),
                        row.getLong("path_version"),
                        json.readValue(row.getString("request"), CausalPathRequest.class)))
                .optional();
        if (header.isEmpty()) return Optional.empty();
        var value = header.orElseThrow();
        return Optional.of(new FinalizationClaim(
                value.jobId(),
                value.claimToken(),
                value.pathVersion(),
                value.request(),
                acceptedAlternatives(value.jobId())));
    }

    private void blockTechnicallyUnfinishableJobs(Instant now) {
        jdbc.sql("""
                UPDATE causal_path_jobs job
                SET status='TECHNICAL_BLOCKED',last_error_code='LEG_REVIEW_FAILED',
                    claimed_until=NULL,claim_token=NULL,updated_at=:now,completed_at=:now
                WHERE job.status='REVIEWING'
                  AND EXISTS (
                    SELECT 1 FROM causal_path_alternatives failed_alternative
                    WHERE failed_alternative.job_id=job.job_id
                      AND EXISTS (
                        SELECT 1 FROM causal_path_alternative_legs failed_link
                        JOIN causal_path_leg_work failed
                          ON failed.material_fingerprint=failed_link.leg_material_fingerprint
                        WHERE failed_link.job_id=failed_alternative.job_id
                          AND failed_link.alternative_index=failed_alternative.alternative_index
                          AND failed.status='FAILED')
                      AND NOT EXISTS (
                        SELECT 1 FROM causal_path_alternative_legs semantic_link
                        JOIN causal_path_leg_work semantic
                          ON semantic.material_fingerprint=semantic_link.leg_material_fingerprint
                        WHERE semantic_link.job_id=failed_alternative.job_id
                          AND semantic_link.alternative_index=failed_alternative.alternative_index
                          AND semantic.status IN ('REJECTED','UNRESOLVED')))
                  AND NOT EXISTS (
                    SELECT 1 FROM causal_path_alternatives viable
                    WHERE viable.job_id=job.job_id
                      AND NOT EXISTS (
                        SELECT 1 FROM causal_path_alternative_legs terminal_link
                        JOIN causal_path_leg_work terminal
                          ON terminal.material_fingerprint=terminal_link.leg_material_fingerprint
                        WHERE terminal_link.job_id=viable.job_id
                          AND terminal_link.alternative_index=viable.alternative_index
                          AND terminal.status IN ('REJECTED','UNRESOLVED','FAILED')))
                """).param("now", utc(now)).update();
    }

    @Override
    @Transactional
    public void complete(FinalizationClaim claim, PathAlternative alternative, UUID pathId, Instant now) {
        var verdicts = legVerdicts(claim.jobId(), alternative.materialFingerprint());
        var steps = new ArrayList<CausalPathCompleted.Step>();
        for (var leg : alternative.legs()) {
            var verdict = verdicts.get(leg.materialFingerprint());
            if (verdict == null || verdict.outcome() != LegVerdict.Outcome.ACCEPTED) {
                throw new IllegalStateException("finalized path contains an unaccepted leg");
            }
            steps.add(new CausalPathCompleted.Step(
                    leg.position(),
                    leg.causeEventId(),
                    leg.effectEventId(),
                    leg.candidateId(),
                    verdict.reviewId(),
                    verdict.evidenceLevel(),
                    verdict.evidenceIds()));
        }
        var message = new CausalPathCompleted(
                UUID.randomUUID(),
                1,
                claim.jobId(),
                pathId,
                claim.pathVersion(),
                claim.request().source().eventId(),
                claim.request().target().eventId(),
                CausalPathCompleted.Status.ACTIVE,
                alternative.materialFingerprint(),
                steps,
                claim.request().correlationId(),
                claim.request().causationId(),
                now);
        publisher.publish(message);
        var updated = jdbc.sql("""
                UPDATE causal_path_jobs SET status='COMPLETED',completed_path_id=:path,
                    completed_path_material_fingerprint=:material,claimed_until=NULL,
                    claim_token=NULL,last_error_code=NULL,updated_at=:at,completed_at=:at
                WHERE job_id=:job AND status='FINALIZING' AND claim_token=:token
                """)
                .param("path", pathId)
                .param("material", alternative.materialFingerprint())
                .param("at", utc(now))
                .param("job", claim.jobId())
                .param("token", claim.claimToken())
                .update();
        if (updated != 1) throw new IllegalStateException("causal path finalization lease is stale");
    }

    @Override
    @Transactional
    public void completeWithoutPath(FinalizationClaim claim, String reason, Instant now) {
        previousCompleted(claim).ifPresent(previous -> {
            var alternative = acceptedAlternatives(previous.jobId()).stream()
                    .filter(item -> item.materialFingerprint().equals(previous.materialFingerprint()))
                    .findFirst()
                    .orElseThrow(() -> new IllegalStateException("previous completed path is unavailable"));
            var verdicts = legVerdicts(previous.jobId(), alternative.materialFingerprint());
            var steps = alternative.legs().stream()
                    .map(leg -> {
                        var verdict = verdicts.get(leg.materialFingerprint());
                        return new CausalPathCompleted.Step(
                                leg.position(),
                                leg.causeEventId(),
                                leg.effectEventId(),
                                leg.candidateId(),
                                verdict.reviewId(),
                                verdict.evidenceLevel(),
                                verdict.evidenceIds());
                    })
                    .toList();
            publisher.publish(new CausalPathCompleted(
                    UUID.randomUUID(),
                    1,
                    claim.jobId(),
                    previous.pathId(),
                    claim.pathVersion(),
                    claim.request().source().eventId(),
                    claim.request().target().eventId(),
                    CausalPathCompleted.Status.REVOKED,
                    alternative.materialFingerprint(),
                    steps,
                    claim.request().correlationId(),
                    claim.request().causationId(),
                    now));
        });
        jdbc.sql("""
                UPDATE causal_path_jobs SET status='NO_PATH',claimed_until=NULL,claim_token=NULL,
                    last_error_code=:reason,updated_at=:at,completed_at=:at
                WHERE job_id=:job AND status='FINALIZING' AND claim_token=:token
                """)
                .param("reason", bounded(reason))
                .param("at", utc(now))
                .param("job", claim.jobId())
                .param("token", claim.claimToken())
                .update();
    }

    private Optional<PreviousCompleted> previousCompleted(FinalizationClaim claim) {
        return jdbc.sql("""
                SELECT job_id,completed_path_id,completed_path_material_fingerprint
                FROM causal_path_jobs
                WHERE source_event_id=:source AND target_event_id=:target AND status='COMPLETED'
                  AND path_version < :version AND completed_path_id IS NOT NULL
                  AND completed_path_material_fingerprint IS NOT NULL
                ORDER BY path_version DESC LIMIT 1
                """)
                .param("source", claim.request().source().eventId())
                .param("target", claim.request().target().eventId())
                .param("version", claim.pathVersion())
                .query((row, number) -> new PreviousCompleted(
                        row.getObject("job_id", UUID.class),
                        row.getObject("completed_path_id", UUID.class),
                        row.getString("completed_path_material_fingerprint")))
                .optional();
    }

    @Override
    public Optional<CausalPathProgress> find(UUID jobId) {
        return jdbc.sql("""
                SELECT job.job_id,job.status,job.alternative_count,job.completed_path_id,job.last_error_code,
                       job.updated_at,(SELECT count(*) FROM causal_path_alternative_legs link
                           JOIN causal_path_leg_work leg ON leg.material_fingerprint=link.leg_material_fingerprint
                           WHERE link.job_id=job.job_id AND leg.status IN ('READY','CLAIMED')) AS pending
                FROM causal_path_jobs job WHERE job.job_id=:job
                """)
                .param("job", jobId)
                .query((row, number) -> new CausalPathProgress(
                        row.getObject("job_id", UUID.class),
                        progressStatus(row.getString("status")),
                        row.getInt("alternative_count"),
                        row.getInt("pending"),
                        row.getObject("completed_path_id", UUID.class),
                        row.getString("last_error_code"),
                        row.getObject("updated_at", OffsetDateTime.class).toInstant()))
                .optional();
    }

    private List<PathAlternative> acceptedAlternatives(UUID jobId) {
        var rows = jdbc.sql("""
                SELECT alternative.alternative_index,alternative.retrieval_rank,
                       alternative.material_fingerprint,alternative.event_ids,
                       link.position,leg.cause_event_id,leg.effect_event_id,leg.candidate_id,
                       leg.material_fingerprint AS leg_fingerprint
                FROM causal_path_alternatives alternative
                JOIN causal_path_alternative_legs link ON link.job_id=alternative.job_id
                    AND link.alternative_index=alternative.alternative_index
                JOIN causal_path_leg_work leg ON leg.material_fingerprint=link.leg_material_fingerprint
                WHERE alternative.job_id=:job AND NOT EXISTS (
                    SELECT 1 FROM causal_path_alternative_legs rejected_link
                    JOIN causal_path_leg_work rejected ON rejected.material_fingerprint=rejected_link.leg_material_fingerprint
                    WHERE rejected_link.job_id=alternative.job_id
                      AND rejected_link.alternative_index=alternative.alternative_index
                      AND rejected.status <> 'ACCEPTED')
                ORDER BY alternative.retrieval_rank,alternative.alternative_index,link.position
                """)
                .param("job", jobId)
                .query((row, number) -> new AlternativeRow(
                        row.getInt("alternative_index"),
                        row.getInt("retrieval_rank"),
                        row.getString("material_fingerprint"),
                        List.of((UUID[]) row.getArray("event_ids").getArray()),
                        row.getInt("position"),
                        row.getObject("cause_event_id", UUID.class),
                        row.getObject("effect_event_id", UUID.class),
                        row.getObject("candidate_id", UUID.class),
                        row.getString("leg_fingerprint")))
                .list();
        var grouped = new LinkedHashMap<Integer, List<AlternativeRow>>();
        rows.forEach(row -> grouped.computeIfAbsent(row.index(), ignored -> new ArrayList<>())
                .add(row));
        return grouped.values().stream()
                .map(group -> {
                    var first = group.getFirst();
                    return new PathAlternative(
                            first.rank(),
                            first.events(),
                            group.stream()
                                    .map(row -> new Leg(
                                            row.position(),
                                            row.cause(),
                                            row.effect(),
                                            row.candidate(),
                                            row.legFingerprint()))
                                    .toList(),
                            first.fingerprint());
                })
                .toList();
    }

    private LinkedHashMap<String, LegVerdict> legVerdicts(UUID jobId, String alternativeFingerprint) {
        var result = new LinkedHashMap<String, LegVerdict>();
        jdbc.sql("""
                SELECT leg.material_fingerprint,leg.review_id,leg.status,leg.evidence_level,leg.evidence_ids
                FROM causal_path_alternatives alternative
                JOIN causal_path_alternative_legs link ON link.job_id=alternative.job_id
                    AND link.alternative_index=alternative.alternative_index
                JOIN causal_path_leg_work leg ON leg.material_fingerprint=link.leg_material_fingerprint
                WHERE alternative.job_id=:job AND alternative.material_fingerprint=:fingerprint
                ORDER BY link.position
                """)
                .param("job", jobId)
                .param("fingerprint", alternativeFingerprint)
                .query((row, number) -> {
                    var ids = List.of((String[]) row.getArray("evidence_ids").getArray());
                    result.put(
                            row.getString("material_fingerprint"),
                            new LegVerdict(
                                    row.getObject("review_id", UUID.class),
                                    LegVerdict.Outcome.valueOf(row.getString("status")),
                                    row.getString("evidence_level"),
                                    ids));
                    return 0;
                })
                .list();
        return result;
    }

    private void requirePlanningLease(UUID jobId, UUID token) {
        if (!jdbc.sql(
                        "SELECT EXISTS (SELECT 1 FROM causal_path_jobs WHERE job_id=:job AND status='PLANNING' AND claim_token=:token)")
                .param("job", jobId)
                .param("token", token)
                .query(Boolean.class)
                .single()) {
            throw new IllegalStateException("causal path planning lease is stale");
        }
    }

    private static CausalPathProgress.Status progressStatus(String status) {
        return switch (status) {
            case "FINALIZING" -> CausalPathProgress.Status.REVIEWING;
            default -> CausalPathProgress.Status.valueOf(status);
        };
    }

    private static OffsetDateTime utc(Instant value) {
        return value.atOffset(ZoneOffset.UTC);
    }

    private static String bounded(String value) {
        var text = value == null ? "UNKNOWN" : value;
        return text.substring(0, Math.min(64, text.length()));
    }

    private record FinalizationHeader(UUID jobId, UUID claimToken, long pathVersion, CausalPathRequest request) {}

    private record PreviousCompleted(UUID jobId, UUID pathId, String materialFingerprint) {}

    private record AlternativeRow(
            int index,
            int rank,
            String fingerprint,
            List<UUID> events,
            int position,
            UUID cause,
            UUID effect,
            UUID candidate,
            String legFingerprint) {}
}
