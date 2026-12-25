package dev.vlfors.chainnews.causality.internal.adapter.persistence;

import dev.vlfors.chainnews.causality.analysisresults.CausalHypothesisSnapshot;
import dev.vlfors.chainnews.causality.internal.adapter.configuration.CausalityProperties;
import dev.vlfors.chainnews.causality.internal.application.analysis.BatchAttempt;
import dev.vlfors.chainnews.causality.internal.application.analysis.BatchCommit;
import dev.vlfors.chainnews.causality.internal.application.analysis.CausalityContractException;
import dev.vlfors.chainnews.causality.internal.application.analysis.ClaimedGroup;
import dev.vlfors.chainnews.causality.internal.application.analysis.EventVersionKey;
import dev.vlfors.chainnews.causality.internal.application.analysis.GroupOrigin;
import dev.vlfors.chainnews.causality.internal.application.analysis.HypothesisBinding;
import dev.vlfors.chainnews.causality.internal.application.analysis.LifecycleChange;
import dev.vlfors.chainnews.causality.internal.application.analysis.ModelRoute;
import dev.vlfors.chainnews.causality.internal.application.analysis.PairAdmission;
import dev.vlfors.chainnews.causality.internal.application.analysis.PreparedBatch;
import dev.vlfors.chainnews.causality.internal.application.port.CausalAnalysisContextProvider.Pair;
import dev.vlfors.chainnews.causality.internal.application.port.CausalAnalysisSpendReader;
import dev.vlfors.chainnews.causality.internal.application.port.CausalAnalysisStore;
import dev.vlfors.chainnews.causality.internal.application.port.CausalityTelemetry;
import dev.vlfors.chainnews.causality.internal.domain.AnalysisResult;
import dev.vlfors.chainnews.causality.internal.domain.CausalAssessment;
import dev.vlfors.chainnews.causality.internal.domain.TargetAnalysisGroup;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import dev.vlfors.chainnews.candidates.targetrefresh.CandidateTargetRefresh;
import dev.vlfors.chainnews.causality.internal.application.analysis.GroupDebounce;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/** PostgreSQL work state; callers own the transaction boundary. */
@Repository
class JdbcCausalAnalysisStore implements CausalAnalysisStore, CausalAnalysisSpendReader {
    private static final TypeReference<List<String>> STRINGS = new TypeReference<>() {};
    /** Raw alternatives; the planner removes temporally impossible paths before its smaller prompt cap. */
    private static final int MAX_RETRIEVED_MECHANISM_PATHS_PER_PAIR = 32;

    private static final int MISSING_DISCOVERY_LEG_RANK_PENALTY = 1_000;
    private static final int MAX_LATE_MECHANISM_REDRIVE_RANK = 8;

    private final JdbcClient jdbc;
    private final ObjectMapper objectMapper;
    private final GroupDebounce debounce;
    private final CausalityTelemetry telemetry;
    private final CandidateTargetRefresh targetRefresh;

    @Autowired
    JdbcCausalAnalysisStore(
            JdbcClient jdbc,
            ObjectMapper objectMapper,
            CausalityProperties properties,
            CausalityTelemetry telemetry,
            CandidateTargetRefresh targetRefresh) {
        this(
                jdbc,
                objectMapper,
                new GroupDebounce(properties.groupQuietPeriod(), properties.groupMaxWait()),
                telemetry,
                targetRefresh);
    }

    JdbcCausalAnalysisStore(
            JdbcClient jdbc,
            ObjectMapper objectMapper,
            GroupDebounce debounce,
            CausalityTelemetry telemetry,
            CandidateTargetRefresh targetRefresh) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
        this.debounce = debounce;
        this.telemetry = telemetry;
        this.targetRefresh = targetRefresh;
    }

    @Override
    public AnalysisTokens analysisTokensSince(Instant since) {
        return jdbc.sql("""
                SELECT coalesce(sum(input_tokens), 0) AS input, coalesce(sum(output_tokens), 0) AS output
                FROM (
                    SELECT input_tokens::bigint, output_tokens::bigint
                    FROM causal_analysis_attempts WHERE created_at >= :since
                    UNION ALL
                    SELECT coalesce((provider_call->>'inputTokens')::bigint, 0),
                           coalesce((provider_call->>'outputTokens')::bigint, 0)
                    FROM causal_open_hypothesis_assessments WHERE completed_at >= :since
                ) paid_analysis
                """)
                .param("since", utc(since))
                .query((row, n) -> new AnalysisTokens(row.getLong("input"), row.getLong("output")))
                .single();
    }

    @Override
    public Set<Pair> openOwnedPairs(Collection<Pair> pairs) {
        if (pairs.isEmpty()) return Set.of();
        var requested = Set.copyOf(pairs);
        var sources = requested.stream()
                .map(pair -> pair.sourceEventId().toString())
                .distinct()
                .toList();
        var targets = requested.stream()
                .map(pair -> pair.targetEventId().toString())
                .distinct()
                .toList();
        var snapshots = jdbc.sql("""
                SELECT version.snapshot::text AS snapshot
                FROM causal_open_hypothesis_current current
                JOIN causal_open_hypothesis_versions version USING (hypothesis_id, hypothesis_version)
                WHERE version.snapshot#>>'{source,eventId}' IN (:sources)
                  AND version.snapshot#>>'{target,eventId}' IN (:targets)
                  AND EXISTS (
                    SELECT 1 FROM causal_open_candidate_intake intake
                    WHERE intake.hypothesis_id=current.hypothesis_id
                      AND intake.status='ACTIVE' AND intake.processing_state='REGISTERED'
                  )
                """)
                .param("sources", sources)
                .param("targets", targets)
                .query((row, n) -> objectMapper.readValue(row.getString("snapshot"), CausalHypothesisSnapshot.class))
                .list();
        var owned = new LinkedHashSet<Pair>();
        for (var snapshot : snapshots) {
            var pair = new Pair(snapshot.source().eventId(), snapshot.target().eventId());
            if (requested.contains(pair) && PairAdmission.openAdmissible(snapshot)) owned.add(pair);
        }
        return Set.copyOf(owned);
    }

    /**
     * Online manifests and the bootstrap export of one target are serialized by a target-scoped
     * transaction lock, so the current group is replaced only by a strictly greater generation
     * even when no target state row exists yet.
     */
    @Override
    public ManifestOutcome registerManifest(
            TargetAnalysisGroup group, GroupOrigin origin, UUID messageId, Instant now) {
        lockTarget(group.targetEventId());
        if (!acceptMessage(messageId, "TARGET_SET", now)) return ManifestOutcome.DUPLICATE;
        var existing = jdbc.sql("""
                SELECT group_id, target_generation FROM causal_target_groups
                WHERE target_event_id = :targetId
                  AND (target_generation = :generation OR (run_id = :runId AND selected_set_fingerprint = :fingerprint))
                """)
                .param("targetId", group.targetEventId())
                .param("generation", group.targetGeneration())
                .param("runId", group.runId())
                .param("fingerprint", group.selectedSetFingerprint())
                .query((row, n) -> Map.entry(row.getObject("group_id", UUID.class), row.getLong("target_generation")))
                .list();
        for (var row : existing) {
            if (row.getKey().equals(group.groupId()) && row.getValue() == group.targetGeneration()) {
                return ManifestOutcome.DUPLICATE;
            }
            throw new CausalityContractException("same target generation or target set with another payload");
        }
        var current = jdbc.sql("""
                SELECT current_generation, current_group_id FROM causal_target_state
                WHERE target_event_id = :targetId FOR UPDATE
                """)
                .param("targetId", group.targetEventId())
                .query((row, n) ->
                        Map.entry(row.getLong("current_generation"), row.getObject("current_group_id", UUID.class)))
                .optional();
        var superseded = current.isPresent() && current.orElseThrow().getKey() >= group.targetGeneration();
        var status = superseded ? "SUPERSEDED" : group.pairs().isEmpty() ? "COMPLETED" : "READY";
        // REL-60: a change of a target that is still waiting keeps the time of its first unanalysed change.
        var pendingSince = current.flatMap(previous -> unanalysedSince(previous.getValue()))
                .orElse(now);
        insertGroup(
                group,
                origin,
                status,
                now,
                pendingSince,
                debounce.availableAt(origin == GroupOrigin.ONLINE, now, pendingSince));
        group.pairs().forEach(pair -> {
            jdbc.sql("""
                    INSERT INTO causal_group_pairs (
                        group_id, candidate_id, lifecycle_version, evaluation_fingerprint, source_event_id, rank,
                        status, route
                    ) VALUES (:groupId, :candidateId, :lifecycle, :evaluation, :sourceId, :rank, :status, 'STANDARD')
                    """)
                    .param("groupId", group.groupId())
                    .param("candidateId", pair.candidateId())
                    .param("lifecycle", pair.lifecycleVersion())
                    .param("evaluation", pair.evaluationFingerprint())
                    .param("sourceId", pair.sourceEventId())
                    .param("rank", pair.rank())
                    .param("status", superseded ? "STALE" : "PENDING")
                    .update();
            upsertCandidate(
                    pair.candidateId(),
                    pair.sourceEventId(),
                    group.targetEventId(),
                    pair.lifecycleVersion(),
                    pair.evaluationFingerprint(),
                    "ACTIVE",
                    now);
        });
        if (superseded) return ManifestOutcome.SUPERSEDED;
        current.ifPresent(previous -> supersede(previous.getValue(), now));
        jdbc.sql("""
                INSERT INTO causal_target_state (target_event_id, current_generation, current_group_id, updated_at)
                VALUES (:targetId, :generation, :groupId, :now)
                ON CONFLICT (target_event_id) DO UPDATE SET current_generation = EXCLUDED.current_generation,
                    current_group_id = EXCLUDED.current_group_id, updated_at = EXCLUDED.updated_at
                WHERE causal_target_state.current_generation < EXCLUDED.current_generation
                """)
                .param("targetId", group.targetEventId())
                .param("generation", group.targetGeneration())
                .param("groupId", group.groupId())
                .param("now", utc(now))
                .update();
        return ManifestOutcome.REGISTERED;
    }

    private void lockTarget(UUID targetEventId) {
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended('causal-target:' || :targetId, 0))")
                .param("targetId", targetEventId.toString())
                .query((row, n) -> Boolean.TRUE)
                .single();
    }

    /** The pending-since time of a group that has not been analysed yet (still waiting or being claimed). */
    private Optional<Instant> unanalysedSince(UUID groupId) {
        return jdbc.sql("""
                SELECT pending_since FROM causal_target_groups
                WHERE group_id = :groupId AND status IN ('READY', 'CLAIMED')
                """)
                .param("groupId", groupId)
                .query((row, n) ->
                        row.getObject("pending_since", OffsetDateTime.class).toInstant())
                .optional();
    }

    private void insertGroup(
            TargetAnalysisGroup group,
            GroupOrigin origin,
            String status,
            Instant now,
            Instant pendingSince,
            Instant availableAt) {
        jdbc.sql("""
                INSERT INTO causal_target_groups (
                    group_id, target_event_id, run_id, target_generation, selected_set_fingerprint, selected_count,
                    manifest, origin, status, ready_at, available_at, created_at, updated_at, pending_since
                ) VALUES (:groupId, :targetId, :runId, :generation, :fingerprint, :count, CAST(:manifest AS JSONB),
                    :origin, :status, :now, :availableAt, :now, :now, :pendingSince)
                """)
                .param("availableAt", utc(availableAt))
                .param("pendingSince", utc(pendingSince))
                .param("groupId", group.groupId())
                .param("targetId", group.targetEventId())
                .param("runId", group.runId())
                .param("generation", group.targetGeneration())
                .param("fingerprint", group.selectedSetFingerprint())
                .param("count", group.pairs().size())
                .param("manifest", objectMapper.writeValueAsString(group))
                .param("origin", origin.name())
                .param("status", status)
                .param("now", utc(now))
                .update();
    }

    private void supersede(UUID groupId, Instant now) {
        jdbc.sql("""
                UPDATE causal_target_groups SET status = 'SUPERSEDED', claimed_until = NULL, updated_at = :now
                WHERE group_id = :groupId AND status IN ('READY', 'CLAIMED')
                """).param("groupId", groupId).param("now", utc(now)).update();
        jdbc.sql("""
                UPDATE causal_group_pairs SET status = 'STALE', last_error_code = 'SUPERSEDED'
                WHERE group_id = :groupId AND status = 'PENDING'
                """).param("groupId", groupId).update();
    }

    @Override
    public LifecycleOutcome registerLifecycle(LifecycleChange change, UUID messageId, Instant now) {
        if (!acceptMessage(messageId, change.type().name(), now)) return LifecycleOutcome.DUPLICATE;
        var inserted = jdbc.sql("""
                INSERT INTO causal_candidate_lifecycle (
                    candidate_id, lifecycle_version, evaluation_fingerprint, message_type, payload_fingerprint, received_at
                ) VALUES (:candidateId, :version, :evaluation, :type, :payload, :now)
                ON CONFLICT (candidate_id, lifecycle_version) DO NOTHING
                """)
                .param("candidateId", change.candidateId())
                .param("version", change.lifecycleVersion())
                .param("evaluation", change.evaluationFingerprint())
                .param("type", change.type().name())
                .param("payload", change.payloadFingerprint())
                .param("now", utc(now))
                .update();
        if (inserted == 0) {
            var stored = jdbc.sql("""
                    SELECT payload_fingerprint FROM causal_candidate_lifecycle
                    WHERE candidate_id = :candidateId AND lifecycle_version = :version
                    """)
                    .param("candidateId", change.candidateId())
                    .param("version", change.lifecycleVersion())
                    .query(String.class)
                    .single()
                    .strip();
            if (!stored.equals(change.payloadFingerprint())) {
                throw new CausalityContractException("same candidate lifecycle version with another payload");
            }
            return LifecycleOutcome.DUPLICATE;
        }
        var applied = upsertCandidate(
                change.candidateId(),
                change.sourceEventId(),
                change.targetEventId(),
                change.lifecycleVersion(),
                change.evaluationFingerprint(),
                change.type() == LifecycleChange.Type.SELECTED ? "ACTIVE" : "STALE",
                now);
        if (!applied) return LifecycleOutcome.STALE;
        // A newer lifecycle step supersedes any pending work of an older evaluation.
        jdbc.sql("""
                UPDATE causal_group_pairs SET status = 'STALE', last_error_code = :code
                WHERE candidate_id = :candidateId AND status = 'PENDING' AND lifecycle_version < :version
                """)
                .param("code", change.type() == LifecycleChange.Type.INVALIDATED ? "INVALIDATED" : "REEVALUATED")
                .param("candidateId", change.candidateId())
                .param("version", change.lifecycleVersion())
                .update();
        return LifecycleOutcome.APPLIED;
    }

    private boolean upsertCandidate(
            UUID candidateId,
            UUID sourceId,
            UUID targetId,
            long version,
            String evaluation,
            String status,
            Instant now) {
        return jdbc.sql("""
                INSERT INTO causal_analysis_candidates (
                    candidate_id, source_event_id, target_event_id, lifecycle_version, evaluation_fingerprint,
                    status, updated_at
                ) VALUES (:candidateId, :sourceId, :targetId, :version, :evaluation, :status, :now)
                ON CONFLICT (candidate_id) DO UPDATE SET lifecycle_version = EXCLUDED.lifecycle_version,
                    evaluation_fingerprint = EXCLUDED.evaluation_fingerprint, status = EXCLUDED.status,
                    updated_at = EXCLUDED.updated_at
                WHERE causal_analysis_candidates.lifecycle_version < EXCLUDED.lifecycle_version
                """)
                        .param("candidateId", candidateId)
                        .param("sourceId", sourceId)
                        .param("targetId", targetId)
                        .param("version", version)
                        .param("evaluation", evaluation)
                        .param("status", status)
                        .param("now", utc(now))
                        .update()
                > 0;
    }

    private boolean acceptMessage(UUID messageId, String type, Instant now) {
        return jdbc.sql("""
                INSERT INTO causal_analysis_inbox (message_id, message_type, received_at)
                VALUES (:messageId, :type, :now) ON CONFLICT (message_id) DO NOTHING
                """)
                        .param("messageId", messageId)
                        .param("type", type)
                        .param("now", utc(now))
                        .update()
                > 0;
    }

    @Override
    public BindingOutcome registerBinding(HypothesisBinding binding, UUID messageId, Instant now) {
        if (!acceptMessage(messageId, "HYPOTHESIS_BINDING", now)) return BindingOutcome.DUPLICATE;
        var inserted = jdbc.sql("""
                INSERT INTO causal_hypothesis_bindings (
                    candidate_id, lifecycle_version, evaluation_fingerprint, hypothesis_id, run_id, target_generation,
                    source_event_id, target_event_id, relation_family, discovery_fingerprint, registered_at
                ) VALUES (:candidateId, :lifecycle, :evaluation, :hypothesisId, :runId, :generation, :sourceId,
                    :targetId, :family, :discovery, :now)
                ON CONFLICT (candidate_id, lifecycle_version, evaluation_fingerprint) DO NOTHING
                """)
                .param("candidateId", binding.candidateId())
                .param("lifecycle", binding.lifecycleVersion())
                .param("evaluation", binding.evaluationFingerprint())
                .param("hypothesisId", binding.hypothesisId())
                .param("runId", binding.runId())
                .param("generation", binding.targetGeneration())
                .param("sourceId", binding.sourceEventId())
                .param("targetId", binding.targetEventId())
                .param("family", binding.relationFamily())
                .param("discovery", binding.discoveryFingerprint())
                .param("now", utc(now))
                .update();
        if (inserted > 0) return BindingOutcome.REGISTERED;
        // A later discovery of the same evaluation (another run) never replaces the binding.
        var same = jdbc.sql("""
                SELECT 1 FROM causal_hypothesis_bindings
                WHERE candidate_id = :candidateId AND lifecycle_version = :lifecycle
                  AND evaluation_fingerprint = :evaluation AND hypothesis_id = :hypothesisId
                  AND source_event_id = :sourceId AND target_event_id = :targetId AND relation_family = :family
                """)
                .param("candidateId", binding.candidateId())
                .param("lifecycle", binding.lifecycleVersion())
                .param("evaluation", binding.evaluationFingerprint())
                .param("hypothesisId", binding.hypothesisId())
                .param("sourceId", binding.sourceEventId())
                .param("targetId", binding.targetEventId())
                .param("family", binding.relationFamily())
                .query(Integer.class)
                .optional()
                .isPresent();
        if (!same) throw new CausalityContractException("candidate evaluation is bound to another hypothesis");
        return BindingOutcome.DUPLICATE;
    }

    @Override
    public boolean bootstrapCompleted() {
        return jdbc.sql("SELECT 1 FROM causal_bootstrap_state WHERE singleton")
                .query(Integer.class)
                .optional()
                .isPresent();
    }

    @Override
    public void markBootstrapCompleted(Instant now) {
        jdbc.sql("""
                INSERT INTO causal_bootstrap_state (singleton, completed_at) VALUES (TRUE, :now)
                ON CONFLICT (singleton) DO NOTHING
                """).param("now", utc(now)).update();
    }

    @Override
    public List<ClaimedGroup> claimReady(
            int window,
            int minimumGroupsWithoutWait,
            Duration onlineWait,
            Duration backfillWait,
            Duration lease,
            Instant now) {
        var ready = jdbc.sql("""
                SELECT grp.group_id, grp.origin, grp.ready_at, grp.attempt_count, grp.manifest::text AS manifest
                FROM causal_target_groups grp
                JOIN causal_target_state state ON state.current_group_id = grp.group_id
                WHERE ((grp.status = 'READY' AND grp.available_at <= :now)
                   OR (grp.status = 'CLAIMED' AND grp.claimed_until < :now))
                  -- readiness fence: only bound pairs, not-current pairs to discard, or nothing pending
                  AND (EXISTS (SELECT 1 FROM causal_group_pairs pair
                               WHERE pair.group_id = grp.group_id AND pair.status = 'PENDING'
                                 AND (EXISTS (SELECT 1 FROM causal_hypothesis_bindings binding
                                              WHERE binding.candidate_id = pair.candidate_id
                                                AND binding.lifecycle_version = pair.lifecycle_version
                                                AND binding.evaluation_fingerprint = pair.evaluation_fingerprint
                                                AND binding.target_generation <= grp.target_generation)
                                      OR NOT EXISTS (SELECT 1 FROM causal_analysis_candidates candidate
                                                     WHERE candidate.candidate_id = pair.candidate_id
                                                       AND candidate.lifecycle_version = pair.lifecycle_version
                                                       AND candidate.evaluation_fingerprint = pair.evaluation_fingerprint
                                                       AND candidate.status = 'ACTIVE')))
                       OR NOT EXISTS (SELECT 1 FROM causal_group_pairs pair
                                      WHERE pair.group_id = grp.group_id AND pair.status = 'PENDING'))
                ORDER BY grp.ready_at, grp.target_event_id, grp.run_id
                LIMIT :window
                FOR UPDATE OF grp SKIP LOCKED
                """)
                .param("now", utc(now))
                .param("window", window)
                .query((row, n) -> new ReadyRow(
                        row.getObject("group_id", UUID.class),
                        GroupOrigin.valueOf(row.getString("origin")),
                        row.getObject("ready_at", OffsetDateTime.class).toInstant(),
                        row.getInt("attempt_count"),
                        row.getString("manifest")))
                .list();
        if (ready.isEmpty()) return List.of();
        // Below a full batch, work waits for neighbours only up to its origin's latency bound.
        var due = ready.size() >= minimumGroupsWithoutWait
                || ready.stream()
                        .anyMatch(row -> !row.readyAt()
                                .plus(row.origin() == GroupOrigin.ONLINE ? onlineWait : backfillWait)
                                .isAfter(now));
        if (!due) return List.of();
        var result = new ArrayList<ClaimedGroup>();
        for (var row : ready) {
            var pending = pendingPairs(row.groupId());
            if (pending.isEmpty()) {
                // Pairs still waiting for their hypothesis binding keep the group ready.
                jdbc.sql("""
                        UPDATE causal_target_groups SET claimed_until = NULL, updated_at = :now,
                            status = CASE WHEN EXISTS (SELECT 1 FROM causal_group_pairs pair
                                                       WHERE pair.group_id = :groupId AND pair.status = 'PENDING')
                                          THEN 'READY' ELSE 'COMPLETED' END
                        WHERE group_id = :groupId
                        """)
                        .param("groupId", row.groupId())
                        .param("now", utc(now))
                        .update();
                continue;
            }
            jdbc.sql("""
                    UPDATE causal_target_groups SET status = 'CLAIMED', claimed_until = :until, updated_at = :now
                    WHERE group_id = :groupId
                    """)
                    .param("until", utc(now.plus(lease)))
                    .param("now", utc(now))
                    .param("groupId", row.groupId())
                    .update();
            result.add(new ClaimedGroup(
                    objectMapper.readValue(row.manifest(), TargetAnalysisGroup.class),
                    row.origin(),
                    row.readyAt(),
                    row.attempts(),
                    pending));
        }
        return List.copyOf(result);
    }

    @Override
    public List<CausalAnalysisStore.MechanismBridge> findMechanismBridges(
            List<CausalAnalysisStore.MechanismRequest> requests) {
        var result = new ArrayList<CausalAnalysisStore.MechanismBridge>();
        for (var request : new LinkedHashSet<>(requests)) {
            var rows = new ArrayList<PathRow>();
            rows.addAll(jdbc.sql("""
                    SELECT first.candidate_id AS first_candidate_id,
                           second.candidate_id AS second_candidate_id,
                           bridge_group.manifest::text AS bridge_manifest,
                           target_group.manifest::text AS target_manifest
                    FROM causal_analysis_candidates first
                    JOIN causal_analysis_candidates second
                      ON second.source_event_id = first.target_event_id
                    JOIN causal_target_state bridge_state
                      ON bridge_state.target_event_id = first.target_event_id
                    JOIN causal_target_groups bridge_group
                      ON bridge_group.group_id = bridge_state.current_group_id
                    JOIN causal_target_state target_state
                      ON target_state.target_event_id = second.target_event_id
                    JOIN causal_target_groups target_group
                      ON target_group.group_id = target_state.current_group_id
                    WHERE first.source_event_id = :sourceId
                      AND second.target_event_id = :targetId
                      AND first.status = 'ACTIVE' AND second.status = 'ACTIVE'
                    ORDER BY first.target_event_id, first.candidate_id, second.candidate_id
                    LIMIT 32
                    """)
                    .param("sourceId", request.source().eventId())
                    .param("targetId", request.target().eventId())
                    .query((row, number) -> new PathRow(
                            List.of(
                                    row.getObject("first_candidate_id", UUID.class),
                                    row.getObject("second_candidate_id", UUID.class)),
                            List.of(
                                    objectMapper.readValue(row.getString("bridge_manifest"), TargetAnalysisGroup.class),
                                    objectMapper.readValue(
                                            row.getString("target_manifest"), TargetAnalysisGroup.class))))
                    .list());
            rows.addAll(jdbc.sql("""
                    SELECT first.candidate_id AS first_candidate_id,
                           second.candidate_id AS second_candidate_id,
                           third.candidate_id AS third_candidate_id,
                           first_group.manifest::text AS first_manifest,
                           second_group.manifest::text AS second_manifest,
                           target_group.manifest::text AS target_manifest
                    FROM causal_analysis_candidates first
                    JOIN causal_analysis_candidates second
                      ON second.source_event_id = first.target_event_id
                    JOIN causal_analysis_candidates third
                      ON third.source_event_id = second.target_event_id
                    JOIN causal_target_state first_state
                      ON first_state.target_event_id = first.target_event_id
                    JOIN causal_target_groups first_group
                      ON first_group.group_id = first_state.current_group_id
                    JOIN causal_target_state second_state
                      ON second_state.target_event_id = second.target_event_id
                    JOIN causal_target_groups second_group
                      ON second_group.group_id = second_state.current_group_id
                    JOIN causal_target_state target_state
                      ON target_state.target_event_id = third.target_event_id
                    JOIN causal_target_groups target_group
                      ON target_group.group_id = target_state.current_group_id
                    WHERE first.source_event_id = :sourceId
                      AND third.target_event_id = :targetId
                      AND first.status = 'ACTIVE' AND second.status = 'ACTIVE' AND third.status = 'ACTIVE'
                      AND first.target_event_id <> second.target_event_id
                      AND first.target_event_id <> third.target_event_id
                      AND second.target_event_id <> first.source_event_id
                    ORDER BY first.target_event_id, second.target_event_id,
                             first.candidate_id, second.candidate_id, third.candidate_id
                    LIMIT 64
                    """)
                    .param("sourceId", request.source().eventId())
                    .param("targetId", request.target().eventId())
                    .query((row, number) -> new PathRow(
                            List.of(
                                    row.getObject("first_candidate_id", UUID.class),
                                    row.getObject("second_candidate_id", UUID.class),
                                    row.getObject("third_candidate_id", UUID.class)),
                            List.of(
                                    objectMapper.readValue(row.getString("first_manifest"), TargetAnalysisGroup.class),
                                    objectMapper.readValue(row.getString("second_manifest"), TargetAnalysisGroup.class),
                                    objectMapper.readValue(
                                            row.getString("target_manifest"), TargetAnalysisGroup.class))))
                    .list());
            var candidates = new ArrayList<CausalAnalysisStore.MechanismBridge>();
            rows.stream()
                    .map(row -> bridge(request, row))
                    .flatMap(Optional::stream)
                    .forEach(candidates::add);
            candidates.addAll(retainedMechanismBridges(request));
            if (candidates.isEmpty()) candidates.addAll(oneGapFactMechanismBridges(request));
            var ordered = candidates.stream()
                    .sorted(Comparator.comparingInt(CausalAnalysisStore.MechanismBridge::retrievalRank)
                            .thenComparingInt(path -> path.candidateIds().size())
                            .thenComparing(path -> path.intermediates().stream()
                                    .map(key -> key.eventId().toString())
                                    .collect(Collectors.joining("/"))))
                    .toList();
            var uniquePaths = new LinkedHashMap<List<EventVersionKey>, CausalAnalysisStore.MechanismBridge>();
            ordered.forEach(path -> uniquePaths.putIfAbsent(path.intermediates(), path));
            result.addAll(uniquePaths.values().stream()
                    .limit(MAX_RETRIEVED_MECHANISM_PATHS_PER_PAIR)
                    .toList());
        }
        return List.copyOf(result);
    }

    /**
     * Recovers a bounded two-leg retrieval path when candidate discovery retained only one adjacent leg. The
     * synthesized leg is deliberately not evidence and carries a large rank penalty: it only lets the supplied
     * intermediate facts reach causal review, where both transitions still have to be assessed independently.
     */
    private List<CausalAnalysisStore.MechanismBridge> oneGapFactMechanismBridges(
            CausalAnalysisStore.MechanismRequest request) {
        var result = new ArrayList<CausalAnalysisStore.MechanismBridge>();
        result.addAll(jdbc.sql("""
                SELECT known.run_id, known.evaluation_fingerprint, known.rank,
                       intermediate.event_id AS intermediate_id,
                       intermediate.event_facts_version AS intermediate_facts_version,
                       intermediate.membership_version AS intermediate_membership_version
                FROM candidate_selection_results known
                JOIN candidate_target_state known_state
                  ON known_state.target_event_id = known.target_event_id
                 AND known_state.active_run_id = known.run_id
                JOIN candidate_search_runs known_run ON known_run.run_id = known.run_id
                JOIN candidate_event_facts intermediate ON intermediate.event_id = known.source_event_id
                JOIN candidate_event_facts source_facts ON source_facts.event_id = :sourceId
                JOIN candidate_event_facts target_facts ON target_facts.event_id = :targetId
                WHERE known.target_event_id = :targetId
                  AND known.rank BETWEEN 1 AND :maxKnownRank
                  AND known.source_event_id NOT IN (:sourceId, :targetId)
                  AND known.source_event_facts_version = intermediate.event_facts_version
                  AND known.source_membership_version = intermediate.membership_version
                  AND source_facts.event_facts_version = :sourceFactsVersion
                  AND source_facts.membership_version = :sourceMembershipVersion
                  AND known_run.target_event_facts_version = :targetFactsVersion
                  AND known_run.target_membership_version = :targetMembershipVersion
                  AND (source_facts.time_start IS NULL OR intermediate.time_start IS NULL
                       OR source_facts.time_start <= intermediate.time_start)
                  AND (intermediate.time_start IS NULL OR target_facts.time_start IS NULL
                       OR intermediate.time_start <= target_facts.time_start)
                  AND (NOT EXISTS (SELECT 1 FROM candidate_event_entities source_entity
                                   WHERE source_entity.event_id = :sourceId)
                       OR NOT EXISTS (SELECT 1 FROM candidate_event_entities intermediate_entity
                                      WHERE intermediate_entity.event_id = intermediate.event_id)
                       OR EXISTS (SELECT 1 FROM candidate_event_entities source_entity
                                  JOIN candidate_event_entities intermediate_entity
                                    ON intermediate_entity.entity_id = source_entity.entity_id
                                  WHERE source_entity.event_id = :sourceId
                                    AND intermediate_entity.event_id = intermediate.event_id))
                ORDER BY known.rank, intermediate.event_id, known.run_id
                LIMIT 8
                """)
                .param("sourceId", request.source().eventId())
                .param("targetId", request.target().eventId())
                .param("maxKnownRank", MAX_LATE_MECHANISM_REDRIVE_RANK)
                .param("sourceFactsVersion", request.source().factsVersion())
                .param("sourceMembershipVersion", request.source().membershipVersion())
                .param("targetFactsVersion", request.target().factsVersion())
                .param("targetMembershipVersion", request.target().membershipVersion())
                .query((row, number) -> {
                    var intermediate = new EventVersionKey(
                            row.getObject("intermediate_id", UUID.class),
                            row.getLong("intermediate_facts_version"),
                            row.getLong("intermediate_membership_version"));
                    return new CausalAnalysisStore.MechanismBridge(
                            request,
                            intermediate,
                            factInferenceLegId(request.source().eventId(), intermediate.eventId()),
                            discoveryLegId(
                                    row.getObject("run_id", UUID.class),
                                    intermediate.eventId(),
                                    request.target().eventId(),
                                    row.getString("evaluation_fingerprint")),
                            MISSING_DISCOVERY_LEG_RANK_PENALTY + row.getInt("rank"));
                })
                .list());
        result.addAll(jdbc.sql("""
                SELECT known.run_id, known.evaluation_fingerprint, known.rank,
                       intermediate.event_id AS intermediate_id,
                       intermediate.event_facts_version AS intermediate_facts_version,
                       intermediate.membership_version AS intermediate_membership_version
                FROM candidate_selection_results known
                JOIN candidate_target_state known_state
                  ON known_state.target_event_id = known.target_event_id
                 AND known_state.active_run_id = known.run_id
                JOIN candidate_search_runs known_run ON known_run.run_id = known.run_id
                JOIN candidate_event_facts intermediate ON intermediate.event_id = known.target_event_id
                JOIN candidate_event_facts source_facts ON source_facts.event_id = :sourceId
                JOIN candidate_event_facts target_facts ON target_facts.event_id = :targetId
                WHERE known.source_event_id = :sourceId
                  AND known.rank BETWEEN 1 AND :maxKnownRank
                  AND known.target_event_id NOT IN (:sourceId, :targetId)
                  AND known.source_event_facts_version = :sourceFactsVersion
                  AND known.source_membership_version = :sourceMembershipVersion
                  AND known_run.target_event_facts_version = intermediate.event_facts_version
                  AND known_run.target_membership_version = intermediate.membership_version
                  AND target_facts.event_facts_version = :targetFactsVersion
                  AND target_facts.membership_version = :targetMembershipVersion
                  AND (source_facts.time_start IS NULL OR intermediate.time_start IS NULL
                       OR source_facts.time_start <= intermediate.time_start)
                  AND (intermediate.time_start IS NULL OR target_facts.time_start IS NULL
                       OR intermediate.time_start <= target_facts.time_start)
                  AND (NOT EXISTS (SELECT 1 FROM candidate_event_entities intermediate_entity
                                   WHERE intermediate_entity.event_id = intermediate.event_id)
                       OR NOT EXISTS (SELECT 1 FROM candidate_event_entities target_entity
                                      WHERE target_entity.event_id = :targetId)
                       OR EXISTS (SELECT 1 FROM candidate_event_entities intermediate_entity
                                  JOIN candidate_event_entities target_entity
                                    ON target_entity.entity_id = intermediate_entity.entity_id
                                  WHERE intermediate_entity.event_id = intermediate.event_id
                                    AND target_entity.event_id = :targetId))
                ORDER BY known.rank, intermediate.event_id, known.run_id
                LIMIT 8
                """)
                .param("sourceId", request.source().eventId())
                .param("targetId", request.target().eventId())
                .param("maxKnownRank", MAX_LATE_MECHANISM_REDRIVE_RANK)
                .param("sourceFactsVersion", request.source().factsVersion())
                .param("sourceMembershipVersion", request.source().membershipVersion())
                .param("targetFactsVersion", request.target().factsVersion())
                .param("targetMembershipVersion", request.target().membershipVersion())
                .query((row, number) -> {
                    var intermediate = new EventVersionKey(
                            row.getObject("intermediate_id", UUID.class),
                            row.getLong("intermediate_facts_version"),
                            row.getLong("intermediate_membership_version"));
                    return new CausalAnalysisStore.MechanismBridge(
                            request,
                            intermediate,
                            discoveryLegId(
                                    row.getObject("run_id", UUID.class),
                                    request.source().eventId(),
                                    intermediate.eventId(),
                                    row.getString("evaluation_fingerprint")),
                            factInferenceLegId(
                                    intermediate.eventId(), request.target().eventId()),
                            MISSING_DISCOVERY_LEG_RANK_PENALTY + row.getInt("rank"));
                })
                .list());
        return List.copyOf(result);
    }

    /**
     * Reads bounded, ranked legs from the active candidate-search runs, including retained NOT_SELECTED rows.
     * These rows are evidence-retrieval hints only. Stable synthetic leg ids keep fingerprints deterministic when
     * a retained row has never been promoted to a causal candidate.
     */
    private List<CausalAnalysisStore.MechanismBridge> retainedMechanismBridges(
            CausalAnalysisStore.MechanismRequest request) {
        var result = new ArrayList<CausalAnalysisStore.MechanismBridge>();
        result.addAll(jdbc.sql("""
                SELECT first.run_id AS first_run_id,
                       first.evaluation_fingerprint AS first_evaluation, first.rank AS first_rank,
                       first.target_event_id AS intermediate_id,
                       first_run.target_event_facts_version AS intermediate_facts_version,
                       first_run.target_membership_version AS intermediate_membership_version,
                       second.run_id AS second_run_id,
                       second.evaluation_fingerprint AS second_evaluation, second.rank AS second_rank
                FROM candidate_selection_results first
                JOIN candidate_target_state first_state
                  ON first_state.target_event_id = first.target_event_id
                 AND first_state.active_run_id = first.run_id
                JOIN candidate_search_runs first_run ON first_run.run_id = first.run_id
                JOIN candidate_selection_results second
                  ON second.source_event_id = first.target_event_id
                JOIN candidate_target_state second_state
                  ON second_state.target_event_id = second.target_event_id
                 AND second_state.active_run_id = second.run_id
                JOIN candidate_search_runs second_run ON second_run.run_id = second.run_id
                WHERE first.source_event_id = :sourceId
                  AND second.target_event_id = :targetId
                  AND first.rank IS NOT NULL AND second.rank IS NOT NULL
                  AND first.source_event_facts_version = :sourceFactsVersion
                  AND first.source_membership_version = :sourceMembershipVersion
                  AND first_run.target_event_facts_version = second.source_event_facts_version
                  AND first_run.target_membership_version = second.source_membership_version
                  AND second_run.target_event_facts_version = :targetFactsVersion
                  AND second_run.target_membership_version = :targetMembershipVersion
                  AND first.target_event_id <> :sourceId
                  AND first.target_event_id <> :targetId
                ORDER BY first.rank + second.rank, first.target_event_id, first.run_id, second.run_id
                LIMIT 32
                """)
                .param("sourceId", request.source().eventId())
                .param("targetId", request.target().eventId())
                .param("sourceFactsVersion", request.source().factsVersion())
                .param("sourceMembershipVersion", request.source().membershipVersion())
                .param("targetFactsVersion", request.target().factsVersion())
                .param("targetMembershipVersion", request.target().membershipVersion())
                .query((row, number) -> {
                    var intermediate = new EventVersionKey(
                            row.getObject("intermediate_id", UUID.class),
                            row.getLong("intermediate_facts_version"),
                            row.getLong("intermediate_membership_version"));
                    return new CausalAnalysisStore.MechanismBridge(
                            request,
                            List.of(intermediate),
                            List.of(
                                    discoveryLegId(
                                            row.getObject("first_run_id", UUID.class),
                                            request.source().eventId(),
                                            intermediate.eventId(),
                                            row.getString("first_evaluation")),
                                    discoveryLegId(
                                            row.getObject("second_run_id", UUID.class),
                                            intermediate.eventId(),
                                            request.target().eventId(),
                                            row.getString("second_evaluation"))),
                            row.getInt("first_rank") + row.getInt("second_rank"));
                })
                .list());
        result.addAll(jdbc.sql("""
                SELECT first.run_id AS first_run_id,
                       first.evaluation_fingerprint AS first_evaluation, first.rank AS first_rank,
                       first.target_event_id AS first_intermediate_id,
                       first_run.target_event_facts_version AS first_intermediate_facts_version,
                       first_run.target_membership_version AS first_intermediate_membership_version,
                       second.run_id AS second_run_id,
                       second.evaluation_fingerprint AS second_evaluation, second.rank AS second_rank,
                       second.target_event_id AS second_intermediate_id,
                       second_run.target_event_facts_version AS second_intermediate_facts_version,
                       second_run.target_membership_version AS second_intermediate_membership_version,
                       third.run_id AS third_run_id,
                       third.evaluation_fingerprint AS third_evaluation, third.rank AS third_rank
                FROM candidate_selection_results first
                JOIN candidate_target_state first_state
                  ON first_state.target_event_id = first.target_event_id
                 AND first_state.active_run_id = first.run_id
                JOIN candidate_search_runs first_run ON first_run.run_id = first.run_id
                JOIN candidate_selection_results second
                  ON second.source_event_id = first.target_event_id
                JOIN candidate_target_state second_state
                  ON second_state.target_event_id = second.target_event_id
                 AND second_state.active_run_id = second.run_id
                JOIN candidate_search_runs second_run ON second_run.run_id = second.run_id
                JOIN candidate_selection_results third
                  ON third.source_event_id = second.target_event_id
                JOIN candidate_target_state third_state
                  ON third_state.target_event_id = third.target_event_id
                 AND third_state.active_run_id = third.run_id
                JOIN candidate_search_runs third_run ON third_run.run_id = third.run_id
                WHERE first.source_event_id = :sourceId
                  AND third.target_event_id = :targetId
                  AND first.rank IS NOT NULL AND second.rank IS NOT NULL AND third.rank IS NOT NULL
                  AND first.source_event_facts_version = :sourceFactsVersion
                  AND first.source_membership_version = :sourceMembershipVersion
                  AND first_run.target_event_facts_version = second.source_event_facts_version
                  AND first_run.target_membership_version = second.source_membership_version
                  AND second_run.target_event_facts_version = third.source_event_facts_version
                  AND second_run.target_membership_version = third.source_membership_version
                  AND third_run.target_event_facts_version = :targetFactsVersion
                  AND third_run.target_membership_version = :targetMembershipVersion
                  AND first.target_event_id <> second.target_event_id
                  AND first.target_event_id <> :sourceId AND first.target_event_id <> :targetId
                  AND second.target_event_id <> :sourceId AND second.target_event_id <> :targetId
                ORDER BY first.rank + second.rank + third.rank,
                         first.target_event_id, second.target_event_id,
                         first.run_id, second.run_id, third.run_id
                LIMIT 64
                """)
                .param("sourceId", request.source().eventId())
                .param("targetId", request.target().eventId())
                .param("sourceFactsVersion", request.source().factsVersion())
                .param("sourceMembershipVersion", request.source().membershipVersion())
                .param("targetFactsVersion", request.target().factsVersion())
                .param("targetMembershipVersion", request.target().membershipVersion())
                .query((row, number) -> {
                    var firstIntermediate = new EventVersionKey(
                            row.getObject("first_intermediate_id", UUID.class),
                            row.getLong("first_intermediate_facts_version"),
                            row.getLong("first_intermediate_membership_version"));
                    var secondIntermediate = new EventVersionKey(
                            row.getObject("second_intermediate_id", UUID.class),
                            row.getLong("second_intermediate_facts_version"),
                            row.getLong("second_intermediate_membership_version"));
                    return new CausalAnalysisStore.MechanismBridge(
                            request,
                            List.of(firstIntermediate, secondIntermediate),
                            List.of(
                                    discoveryLegId(
                                            row.getObject("first_run_id", UUID.class),
                                            request.source().eventId(),
                                            firstIntermediate.eventId(),
                                            row.getString("first_evaluation")),
                                    discoveryLegId(
                                            row.getObject("second_run_id", UUID.class),
                                            firstIntermediate.eventId(),
                                            secondIntermediate.eventId(),
                                            row.getString("second_evaluation")),
                                    discoveryLegId(
                                            row.getObject("third_run_id", UUID.class),
                                            secondIntermediate.eventId(),
                                            request.target().eventId(),
                                            row.getString("third_evaluation"))),
                            row.getInt("first_rank") + row.getInt("second_rank") + row.getInt("third_rank"));
                })
                .list());
        return List.copyOf(result);
    }

    private static UUID discoveryLegId(UUID runId, UUID sourceId, UUID targetId, String evaluationFingerprint) {
        return UUID.nameUUIDFromBytes(("retained-discovery-leg-v1|" + runId + "|" + sourceId + "|" + targetId + "|"
                        + evaluationFingerprint.strip())
                .getBytes(StandardCharsets.UTF_8));
    }

    private static UUID factInferenceLegId(UUID sourceId, UUID targetId) {
        return UUID.nameUUIDFromBytes(
                ("fact-inference-leg-v1|" + sourceId + "|" + targetId).getBytes(StandardCharsets.UTF_8));
    }

    private static Optional<CausalAnalysisStore.MechanismBridge> bridge(
            CausalAnalysisStore.MechanismRequest request, PathRow row) {
        if (row.candidateIds().size() != row.groups().size()) return Optional.empty();
        var intermediates = new ArrayList<EventVersionKey>();
        var rank = 0;
        var expectedSource = request.source();
        for (int index = 0; index < row.groups().size(); index++) {
            var group = row.groups().get(index);
            var candidateId = row.candidateIds().get(index);
            var pair = group.pairs().stream()
                    .filter(candidate -> candidate.candidateId().equals(candidateId))
                    .findFirst();
            if (pair.isEmpty()) return Optional.empty();
            var selected = pair.orElseThrow();
            if (!selected.sourceEventId().equals(expectedSource.eventId())
                    || selected.sourceFactsVersion() != expectedSource.factsVersion()
                    || selected.sourceMembershipVersion() != expectedSource.membershipVersion()) {
                return Optional.empty();
            }
            var edgeTarget = new EventVersionKey(
                    group.targetEventId(), group.targetFactsVersion(), group.targetMembershipVersion());
            var last = index == row.groups().size() - 1;
            if (last) {
                if (!edgeTarget.equals(request.target())) return Optional.empty();
            } else {
                intermediates.add(edgeTarget);
            }
            expectedSource = edgeTarget;
            rank += selected.rank();
        }
        var distinct = new LinkedHashSet<UUID>();
        distinct.add(request.source().eventId());
        intermediates.forEach(key -> distinct.add(key.eventId()));
        distinct.add(request.target().eventId());
        if (distinct.size() != intermediates.size() + 2) return Optional.empty();
        return Optional.of(new CausalAnalysisStore.MechanismBridge(request, intermediates, row.candidateIds(), rank));
    }

    private record PathRow(List<UUID> candidateIds, List<TargetAnalysisGroup> groups) {}

    /**
     * Re-checks candidate actuality before work is handed out: a pair whose candidate already
     * has a newer lifecycle step or another evaluation (for example an invalidation consumed
     * before the manifest) becomes STALE and never reaches the LLM.
     */
    private Map<UUID, ClaimedGroup.PairWork> pendingPairs(UUID groupId) {
        jdbc.sql("""
                UPDATE causal_group_pairs pair SET status = 'STALE', last_error_code = 'CANDIDATE_NOT_CURRENT'
                WHERE pair.group_id = :groupId AND pair.status = 'PENDING'
                  AND NOT EXISTS (
                      SELECT 1 FROM causal_analysis_candidates candidate
                      WHERE candidate.candidate_id = pair.candidate_id
                        AND candidate.lifecycle_version = pair.lifecycle_version
                        AND candidate.evaluation_fingerprint = pair.evaluation_fingerprint
                        AND candidate.status = 'ACTIVE'
                  )
                """).param("groupId", groupId).update();
        var result = new LinkedHashMap<UUID, ClaimedGroup.PairWork>();
        jdbc.sql("""
                SELECT pair.candidate_id, binding.hypothesis_id, pair.route, pair.redrive_count,
                    pair.quality_hints::text AS hints, pair.standard_draft::text AS draft
                FROM causal_group_pairs pair
                JOIN causal_target_groups grp ON grp.group_id = pair.group_id
                JOIN causal_hypothesis_bindings binding ON binding.candidate_id = pair.candidate_id
                    AND binding.lifecycle_version = pair.lifecycle_version
                    AND binding.evaluation_fingerprint = pair.evaluation_fingerprint
                    AND binding.target_generation <= grp.target_generation
                WHERE pair.group_id = :groupId AND pair.status = 'PENDING'
                """)
                .param("groupId", groupId)
                .query((row, n) -> new ClaimedGroup.PairWork(
                        row.getObject("candidate_id", UUID.class),
                        row.getObject("hypothesis_id", UUID.class),
                        ModelRoute.valueOf(row.getString("route")),
                        row.getInt("redrive_count"),
                        objectMapper.readValue(row.getString("hints"), STRINGS),
                        draft(row.getString("draft"))))
                .list()
                .forEach(work -> result.put(work.candidateId(), work));
        return result;
    }

    /** A draft of an older assessment contract is not reusable and is dropped. */
    private CausalAssessment draft(String json) {
        if (json == null) return null;
        try {
            return objectMapper.readValue(json, CausalAssessment.class);
        } catch (RuntimeException olderContract) {
            return null;
        }
    }

    @Override
    public Optional<AnalysisResult> latestPairAnalysis(UUID candidateId, String pairFingerprint) {
        return jdbc.sql("""
                SELECT result::text AS result FROM causal_analysis_results
                WHERE candidate_id = :candidateId AND pair_fingerprint = :pairFingerprint
                  AND contract_version = 2 AND quality_status = 'PASSED'
                ORDER BY completed_at DESC LIMIT 1
                """)
                .param("candidateId", candidateId)
                .param("pairFingerprint", pairFingerprint)
                .query((row, n) -> objectMapper.readValue(row.getString("result"), AnalysisResult.class))
                .optional();
    }

    @Override
    public Map<String, AnalysisResult> cachedResults(String groupInputFingerprint) {
        var result = new HashMap<String, AnalysisResult>();
        jdbc.sql("""
                SELECT cache.source_event_id, cache.evaluation_fingerprint, res.result::text AS result
                FROM causal_group_cache cache
                JOIN causal_analysis_results res ON res.analysis_id = cache.analysis_id
                WHERE cache.group_input_fingerprint = :fingerprint AND res.contract_version = 2
                """)
                .param("fingerprint", groupInputFingerprint)
                .query((row, n) -> Map.entry(
                        row.getObject("source_event_id", UUID.class) + "|"
                                + row.getString("evaluation_fingerprint").strip(),
                        objectMapper.readValue(row.getString("result"), AnalysisResult.class)))
                .list()
                .forEach(entry -> result.put(entry.getKey(), entry.getValue()));
        return result;
    }

    @Override
    public void saveBatch(PreparedBatch batch, Instant now) {
        var composition = batch.groups().stream()
                .map(group -> Map.of(
                        "chunk",
                        group.chunk().key(),
                        "groupInputFingerprint",
                        group.groupInputFingerprint(),
                        "contextFingerprint",
                        group.contextFingerprint(),
                        "candidates",
                        group.pairs().stream()
                                .map(pair -> pair.pair().candidateId().toString())
                                .toList()))
                .toList();
        jdbc.sql("""
                INSERT INTO causal_analysis_batches (
                    batch_id, batch_fingerprint, route, composition, local_refs, estimated_input_tokens,
                    estimated_output_tokens, created_at
                ) VALUES (:batchId, :fingerprint, :route, CAST(:composition AS JSONB), CAST(:refs AS JSONB),
                    :input, :output, :now)
                """)
                .param("batchId", batch.batchId())
                .param("fingerprint", batch.batchFingerprint())
                .param("route", batch.route().name())
                .param("composition", objectMapper.writeValueAsString(composition))
                .param("refs", objectMapper.writeValueAsString(batch.refs()))
                .param("input", Math.max(1, batch.estimatedInputTokens()))
                .param("output", Math.max(1, batch.estimatedOutputTokens()))
                .param("now", utc(now))
                .update();
        jdbc.sql("""
                INSERT INTO causal_analysis_batch_executions (batch_id, status, updated_at)
                VALUES (:batchId, 'RUNNING', :now)
                """).param("batchId", batch.batchId()).param("now", utc(now)).update();
        // The caller holds a fresh lease on these groups, so any still-active item of the same evaluation belongs to
        // a batch whose worker died (lease expired) before its commit deactivated it. Retire it, or the active
        // unique key would reject this batch on every retry and wedge the group.
        batch.groups()
                .forEach(group -> group.pairs()
                        .forEach(pair -> jdbc.sql("""
                WITH abandoned AS (
                    UPDATE causal_analysis_batch_items SET active = FALSE, item_status = 'FAILED'
                    WHERE active AND candidate_id = :candidateId AND lifecycle_version = :lifecycle
                    RETURNING batch_id)
                UPDATE causal_analysis_batch_executions SET status = 'FAILED', updated_at = :now
                WHERE batch_id IN (SELECT batch_id FROM abandoned) AND status IN ('ASSEMBLED', 'RUNNING')
                """)
                                .param("candidateId", pair.pair().candidateId())
                                .param("lifecycle", pair.pair().lifecycleVersion())
                                .param("now", utc(now))
                                .update()));
        batch.groups()
                .forEach(group -> group.pairs()
                        .forEach(pair -> jdbc.sql("""
                INSERT INTO causal_analysis_batch_items (batch_id, group_id, candidate_id, lifecycle_version, active, item_status)
                VALUES (:batchId, :groupId, :candidateId, :lifecycle, TRUE, 'PENDING')
                """)
                                .param("batchId", batch.batchId())
                                .param("groupId", group.chunk().group().groupId())
                                .param("candidateId", pair.pair().candidateId())
                                .param("lifecycle", pair.pair().lifecycleVersion())
                                .update()));
    }

    @Override
    public void recordAttempt(BatchAttempt attempt) {
        var call = Optional.ofNullable(attempt.call());
        jdbc.sql("""
                INSERT INTO causal_analysis_attempts (
                    attempt_id, batch_id, route, status, provider, model, input_tokens, output_tokens,
                    cached_input_tokens, latency_ms, finish_reason, request_fingerprint, response_fingerprint,
                    repaired, error_code, raw_response, created_at
                ) VALUES (:attemptId, :batchId, :route, :status, :provider, :model, :input, :output, :cached,
                    :latency, :finish, :request, :response, :repaired, :error, :raw, :now)
                """)
                .param("attemptId", attempt.attemptId())
                .param("batchId", attempt.batchId())
                .param("route", attempt.route().name())
                .param("status", attempt.status().name())
                .param("provider", call.map(it -> it.provider()).orElse(null))
                .param("model", call.map(it -> it.model()).orElse(null))
                .param("input", call.map(it -> it.inputTokens()).orElse(null))
                .param("output", call.map(it -> it.outputTokens()).orElse(null))
                .param("cached", call.map(it -> it.cachedInputTokens()).orElse(null))
                .param("latency", call.map(it -> it.latencyMillis()).orElse(null))
                .param("finish", call.map(it -> it.finishReason()).orElse(null))
                .param("request", call.map(it -> it.requestFingerprint()).orElse(null))
                .param("response", call.map(it -> it.responseFingerprint()).orElse(null))
                .param("repaired", call.map(it -> it.repaired()).orElse(false))
                .param("error", attempt.errorCode())
                .param("raw", call.map(it -> it.rawResponse()).orElse(null))
                .param("now", utc(attempt.createdAt()))
                .update();
    }

    @Override
    public List<AnalysisResult> commit(BatchCommit commit, Instant now) {
        var published = new ArrayList<AnalysisResult>();
        for (var group : commit.groups()) {
            var currentGroup = jdbc.sql("""
                    SELECT current_group_id FROM causal_target_state WHERE target_event_id = :targetId FOR UPDATE
                    """)
                    .param("targetId", group.targetEventId())
                    .query(UUID.class)
                    .optional();
            var isCurrent =
                    currentGroup.isPresent() && currentGroup.orElseThrow().equals(group.groupId());
            for (var result : group.results()) {
                var inserted = insertResult(result);
                if (inserted
                        && result.batchId() != null
                        && result.reusedFromAnalysisId() == null
                        && result.qualityStatus() != AnalysisResult.QualityStatus.DETERMINISTIC) {
                    jdbc.sql("""
                            INSERT INTO causal_group_cache (group_input_fingerprint, source_event_id, evaluation_fingerprint, analysis_id)
                            VALUES (:fingerprint, :sourceId, :evaluation, :analysisId) ON CONFLICT DO NOTHING
                            """)
                            .param("fingerprint", result.groupInputFingerprint())
                            .param("sourceId", result.sourceEventId())
                            .param("evaluation", result.evaluationFingerprint())
                            .param("analysisId", result.analysisId())
                            .update();
                }
                var pairUpdated = jdbc.sql("""
                        UPDATE causal_group_pairs SET status = 'COMPLETED', analysis_id = :analysisId, last_error_code = NULL
                        WHERE group_id = :groupId AND candidate_id = :candidateId AND status = 'PENDING'
                        """)
                                .param("analysisId", existingAnalysisId(result, inserted))
                                .param("groupId", group.groupId())
                                .param("candidateId", result.candidateId())
                                .update()
                        > 0;
                if (inserted && pairUpdated && isCurrent && candidateCurrent(result)) published.add(result);
                markItem(commit.batchId(), result.candidateId(), "COMPLETED");
            }
            var staleTransitions = 0;
            for (var stale : group.stale().entrySet()) {
                var updated = setPairStatus(group.groupId(), stale.getKey(), "STALE", stale.getValue()) > 0;
                if (updated && "STALE_CONTEXT".equals(stale.getValue())) staleTransitions++;
                markItem(commit.batchId(), stale.getKey(), "STALE");
            }
            if (staleTransitions > 0) {
                targetRefresh.request(
                        group.targetEventId(),
                        group.targetGeneration(),
                        group.groupId(),
                        correlationOf(group.groupId()));
            }
            group.failed().forEach((candidateId, code) -> {
                setPairStatus(group.groupId(), candidateId, "FAILED", code);
                markItem(commit.batchId(), candidateId, "FAILED");
            });
            group.redrive().forEach((candidateId, redrive) -> {
                jdbc.sql("""
                        UPDATE causal_group_pairs SET
                            route = :route,
                            redrive_count = redrive_count + CASE WHEN :counts THEN 1 ELSE 0 END,
                            quality_hints = CAST(:hints AS JSONB),
                            standard_draft = COALESCE(CAST(:draft AS JSONB), standard_draft),
                            last_error_code = :code,
                            status = CASE WHEN redrive_count + CASE WHEN :counts THEN 1 ELSE 0 END > :max
                                          THEN 'FAILED' ELSE 'PENDING' END
                        WHERE group_id = :groupId AND candidate_id = :candidateId AND status = 'PENDING'
                        """)
                        .param("route", redrive.route().name())
                        .param("counts", redrive.countsAgainstLimit())
                        .param("hints", objectMapper.writeValueAsString(redrive.hints()))
                        .param(
                                "draft",
                                redrive.standardDraft() == null
                                        ? null
                                        : objectMapper.writeValueAsString(redrive.standardDraft()))
                        .param("code", redrive.countsAgainstLimit() ? redriveCode(redrive.hints()) : "ESCALATED")
                        .param("max", commit.maxPairRedrives())
                        .param("groupId", group.groupId())
                        .param("candidateId", candidateId)
                        .update();
                markItem(commit.batchId(), candidateId, redrive.countsAgainstLimit() ? "INVALID" : "ESCALATED");
            });
            if (group.groupResult() != null) {
                jdbc.sql("""
                        UPDATE causal_target_groups SET group_result = CAST(:result AS JSONB)
                        WHERE group_id = :groupId AND group_result IS NULL
                        """)
                        .param("result", objectMapper.writeValueAsString(group.groupResult()))
                        .param("groupId", group.groupId())
                        .update();
            }
            jdbc.sql("""
                    UPDATE causal_target_groups SET
                        status = CASE
                            WHEN status = 'SUPERSEDED' THEN 'SUPERSEDED'
                            WHEN EXISTS (SELECT 1 FROM causal_group_pairs pair
                                         WHERE pair.group_id = :groupId AND pair.status = 'PENDING') THEN 'READY'
                            WHEN EXISTS (SELECT 1 FROM causal_group_pairs pair
                                         WHERE pair.group_id = :groupId AND pair.status = 'FAILED') THEN 'FAILED'
                            WHEN EXISTS (SELECT 1 FROM causal_group_pairs pair
                                         WHERE pair.group_id = :groupId AND pair.status = 'BUDGET_BLOCKED')
                                THEN 'BUDGET_BLOCKED'
                            ELSE 'COMPLETED' END,
                        claimed_until = NULL, available_at = :now,
                        last_error_code = COALESCE(:code, last_error_code), updated_at = :now
                    WHERE group_id = :groupId
                    """)
                    .param("groupId", group.groupId())
                    .param("now", utc(now))
                    .param("code", group.groupErrorCode())
                    .update();
        }
        if (commit.batchId() != null) {
            jdbc.sql("""
                    UPDATE causal_analysis_batch_executions SET status = :status, updated_at = :now WHERE batch_id = :batchId
                    """)
                    .param(
                            "status",
                            switch (commit.batchExecutionStatus()) {
                                case "COMPLETED", "PARTIAL", "FAILED" -> commit.batchExecutionStatus();
                                default -> "COMPLETED";
                            })
                    .param("now", utc(now))
                    .param("batchId", commit.batchId())
                    .update();
            jdbc.sql("UPDATE causal_analysis_batch_items SET active = FALSE WHERE batch_id = :batchId")
                    .param("batchId", commit.batchId())
                    .update();
        }
        return List.copyOf(published);
    }

    @Override
    public void budgetBlock(UUID groupId, Set<UUID> candidateIds, String reason) {
        if (candidateIds.isEmpty()) return;
        jdbc.sql("""
                UPDATE causal_group_pairs SET status='BUDGET_BLOCKED', last_error_code=:reason
                WHERE group_id=:groupId AND candidate_id IN (:candidateIds) AND status='PENDING'
                """)
                .param("reason", reason)
                .param("groupId", groupId)
                .param("candidateIds", candidateIds)
                .update();
    }

    private static String redriveCode(List<String> hints) {
        if (hints == null || hints.isEmpty()) return "REDRIVE";
        var code = "REDRIVE:" + hints.getFirst();
        return code.length() <= 64 ? code : code.substring(0, 64);
    }

    /**
     * REL-62: why this candidate was analysed: NEW_PAIR (first analysis), RULES_CHANGED (analysis or analyzer
     * version), PAIR_CHANGED (the pair's own facts, evidence or temporal assessment), GROUP_CHANGED (only the
     * group around it changed), REUSED (copied from an equal earlier group input).
     */
    String reanalysisReason(AnalysisResult result, String pairFingerprint) {
        if (result.reusedFromAnalysisId() != null) return "REUSED";
        var previous = jdbc.sql("""
                SELECT analysis_version, analyzer_version, pair_fingerprint FROM causal_analysis_results
                WHERE candidate_id = :candidateId AND analysis_id <> :analysisId
                ORDER BY completed_at DESC LIMIT 1
                """)
                .param("candidateId", result.candidateId())
                .param("analysisId", result.analysisId())
                .query((row, n) -> new String[] {
                    row.getString("analysis_version"),
                    row.getString("analyzer_version"),
                    row.getString("pair_fingerprint")
                })
                .optional();
        if (previous.isEmpty()) return "NEW_PAIR";
        var row = previous.orElseThrow();
        if (!Objects.equals(row[0], result.analysisVersion())
                || !Objects.equals(row[1], result.analyzer().analyzerVersion())) return "RULES_CHANGED";
        if (row[2] == null || !row[2].strip().equals(pairFingerprint)) return "PAIR_CHANGED";
        return "GROUP_CHANGED";
    }

    private boolean insertResult(AnalysisResult result) {
        var pairFingerprint = result.pairFingerprint();
        var reason = reanalysisReason(result, pairFingerprint);
        var inserted = jdbc.sql("""
                INSERT INTO causal_analysis_results (
                    analysis_id, batch_id, group_id, candidate_id, candidate_lifecycle_version, evaluation_fingerprint,
                    source_event_id, target_event_id, analysis_version, group_input_fingerprint, input_fingerprint,
                    quality_status, conclusion, temporal_plausibility, analyzer_version, reused_from_analysis_id,
                    result, completed_at, contract_version, hypothesis_id, pair_fingerprint, reanalysis_reason
                ) VALUES (:analysisId, :batchId, :groupId, :candidateId, :lifecycle, :evaluation, :sourceId, :targetId,
                    :analysisVersion, :groupInput, :input, :quality, :conclusion, :plausibility, :analyzer, :reused,
                    CAST(:result AS JSONB), :completedAt, :contractVersion, :hypothesisId, :pairFingerprint, :reason)
                ON CONFLICT (group_id, candidate_id, candidate_lifecycle_version, evaluation_fingerprint,
                    analysis_version, input_fingerprint) DO NOTHING
                """)
                        .param("pairFingerprint", pairFingerprint)
                        .param("reason", reason)
                        .param("analysisId", result.analysisId())
                        .param("batchId", result.batchId())
                        .param("groupId", result.groupId())
                        .param("candidateId", result.candidateId())
                        .param("lifecycle", result.candidateLifecycleVersion())
                        .param("evaluation", result.evaluationFingerprint())
                        .param("sourceId", result.sourceEventId())
                        .param("targetId", result.targetEventId())
                        .param("analysisVersion", result.analysisVersion())
                        .param("groupInput", result.groupInputFingerprint())
                        .param("input", result.inputFingerprint())
                        .param("quality", result.qualityStatus().name())
                        .param("conclusion", result.assessment().conclusion().name())
                        .param("plausibility", result.temporal().plausibility().name())
                        .param("analyzer", result.analyzer().analyzerVersion())
                        .param("reused", result.reusedFromAnalysisId())
                        .param("result", objectMapper.writeValueAsString(result))
                        .param("completedAt", utc(result.completedAt()))
                        .param("contractVersion", result.contractVersion())
                        .param("hypothesisId", result.hypothesisId())
                        .update()
                > 0;
        if (inserted) telemetry.analysisReason(reason);
        return inserted;
    }

    private UUID existingAnalysisId(AnalysisResult result, boolean inserted) {
        if (inserted) return result.analysisId();
        return jdbc.sql("""
                SELECT analysis_id FROM causal_analysis_results
                WHERE group_id = :groupId AND candidate_id = :candidateId AND candidate_lifecycle_version = :lifecycle
                  AND evaluation_fingerprint = :evaluation AND analysis_version = :analysisVersion
                  AND input_fingerprint = :input
                """)
                .param("groupId", result.groupId())
                .param("candidateId", result.candidateId())
                .param("lifecycle", result.candidateLifecycleVersion())
                .param("evaluation", result.evaluationFingerprint())
                .param("analysisVersion", result.analysisVersion())
                .param("input", result.inputFingerprint())
                .query(UUID.class)
                .single();
    }

    /** Fencing: completion only for the candidate's latest known lifecycle and evaluation. */
    private boolean candidateCurrent(AnalysisResult result) {
        return jdbc.sql("""
                SELECT 1 FROM causal_analysis_candidates
                WHERE candidate_id = :candidateId AND lifecycle_version = :lifecycle
                  AND evaluation_fingerprint = :evaluation AND status = 'ACTIVE'
                FOR SHARE
                """)
                .param("candidateId", result.candidateId())
                .param("lifecycle", result.candidateLifecycleVersion())
                .param("evaluation", result.evaluationFingerprint())
                .query(Integer.class)
                .optional()
                .isPresent();
    }

    private int setPairStatus(UUID groupId, UUID candidateId, String status, String code) {
        return jdbc.sql("""
                UPDATE causal_group_pairs SET status = :status, last_error_code = :code
                WHERE group_id = :groupId AND candidate_id = :candidateId AND status = 'PENDING'
                """)
                .param("status", status)
                .param("code", code)
                .param("groupId", groupId)
                .param("candidateId", candidateId)
                .update();
    }

    private UUID correlationOf(UUID groupId) {
        var raw = jdbc.sql("SELECT manifest->>'correlationId' FROM causal_target_groups WHERE group_id = :groupId")
                .param("groupId", groupId)
                .query(String.class)
                .optional()
                .orElse(null);
        if (raw == null || raw.isBlank()) return groupId;
        try {
            return UUID.fromString(raw);
        } catch (IllegalArgumentException exception) {
            return groupId;
        }
    }

    private void markItem(UUID batchId, UUID candidateId, String status) {
        if (batchId == null) return;
        jdbc.sql("""
                UPDATE causal_analysis_batch_items SET item_status = :status
                WHERE batch_id = :batchId AND candidate_id = :candidateId
                """)
                .param("status", status)
                .param("batchId", batchId)
                .param("candidateId", candidateId)
                .update();
    }

    @Override
    public void release(UUID groupId, Instant availableAt, String errorCode, boolean countAttempt, int maxAttempts) {
        var attempts = jdbc.sql("""
                UPDATE causal_target_groups SET
                    attempt_count = attempt_count + CASE WHEN :count THEN 1 ELSE 0 END,
                    available_at = :availableAt, last_error_code = :code, claimed_until = NULL,
                    status = CASE WHEN status IN ('READY', 'CLAIMED') THEN 'READY' ELSE status END, updated_at = now()
                WHERE group_id = :groupId
                RETURNING attempt_count, status
                """)
                .param("count", countAttempt)
                .param("availableAt", utc(availableAt))
                .param("code", errorCode)
                .param("groupId", groupId)
                .query((row, n) -> Map.entry(row.getInt("attempt_count"), row.getString("status")))
                .optional();
        if (attempts.isPresent()
                && attempts.orElseThrow().getKey() >= maxAttempts
                && attempts.orElseThrow().getValue().equals("READY")) {
            jdbc.sql("UPDATE causal_target_groups SET status = 'FAILED' WHERE group_id = :groupId")
                    .param("groupId", groupId)
                    .update();
            jdbc.sql("""
                    UPDATE causal_group_pairs SET status = 'FAILED', last_error_code = :code
                    WHERE group_id = :groupId AND status = 'PENDING'
                    """).param("code", errorCode).param("groupId", groupId).update();
        }
    }

    @Override
    public int redriveFailedGroups(UUID groupId, Instant now, int limit) {
        var groups = jdbc.sql("""
                WITH due AS (
                    SELECT grp.group_id FROM causal_target_groups grp
                    WHERE grp.status = 'FAILED'
                      AND (CAST(:groupId AS UUID) IS NULL OR grp.group_id = CAST(:groupId AS UUID))
                      AND NOT EXISTS (SELECT 1 FROM causal_target_groups newer
                                      WHERE newer.target_event_id = grp.target_event_id
                                        AND newer.target_generation > grp.target_generation)
                    ORDER BY grp.updated_at, grp.group_id
                    LIMIT :limit
                    FOR UPDATE SKIP LOCKED)
                UPDATE causal_target_groups grp SET status = 'READY', attempt_count = 0, available_at = :now,
                    claimed_until = NULL, last_error_code = 'OPERATOR_REDRIVE', updated_at = :now
                FROM due WHERE grp.group_id = due.group_id
                RETURNING grp.group_id
                """)
                .param("groupId", groupId)
                .param("now", utc(now))
                .param("limit", limit)
                .query(UUID.class)
                .list();
        if (!groups.isEmpty()) {
            jdbc.sql("""
                    UPDATE causal_group_pairs SET status = 'PENDING', redrive_count = 0, last_error_code = 'OPERATOR_REDRIVE'
                    WHERE group_id IN (:groups) AND status = 'FAILED'
                    """).param("groups", groups).update();
        }
        return groups.size();
    }

    @Override
    public int deleteTechnicalPayloadBefore(Instant cutoff) {
        return jdbc.sql("""
                UPDATE causal_analysis_attempts SET raw_response = NULL
                WHERE created_at < :cutoff AND raw_response IS NOT NULL
                """).param("cutoff", utc(cutoff)).update();
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }

    private record ReadyRow(UUID groupId, GroupOrigin origin, Instant readyAt, int attempts, String manifest) {}
}
