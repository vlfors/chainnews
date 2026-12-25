package dev.vlfors.chainnews.candidates.internal.adapter.persistence;

import dev.vlfors.chainnews.candidates.internal.application.generation.CandidateRemovalReason;
import dev.vlfors.chainnews.candidates.internal.application.generation.CandidateSelectionInvariant;
import dev.vlfors.chainnews.candidates.internal.application.port.CandidateGenerationStore;
import dev.vlfors.chainnews.candidates.internal.application.port.CandidateSearchTelemetry;
import dev.vlfors.chainnews.candidates.internal.domain.Fingerprint;
import dev.vlfors.chainnews.candidates.targetsets.CandidateTargetSet;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.ObjectMapper;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Repository
class JdbcCandidateGenerationStore implements CandidateGenerationStore {
    private final JdbcClient jdbc;
    private final ObjectMapper objectMapper;
    private final CandidateSearchTelemetry telemetry;
    private final CandidateTargetSetLoader targetSets;

    JdbcCandidateGenerationStore(
            JdbcClient jdbc,
            ObjectMapper objectMapper,
            CandidateSearchTelemetry telemetry,
            CandidateTargetSetLoader targetSets) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
        this.telemetry = telemetry;
        this.targetSets = targetSets;
    }

    @Override
    public void lockConfiguration(long expectedGeneration, Fingerprint expectedFingerprint) {
        var state = jdbc.sql("""
                SELECT config_generation, config_fingerprint
                FROM candidate_configuration_state WHERE singleton FOR SHARE
                """)
                .query((row, number) -> new ConfigState(
                        row.getLong("config_generation"),
                        row.getString("config_fingerprint").strip()))
                .single();
        if (state.generation() != expectedGeneration || !state.fingerprint().equals(expectedFingerprint.value())) {
            throw new CandidateWorkerFencedException("candidate worker configuration is fenced");
        }
    }

    @Override
    public long lockTarget(UUID targetEventId) {
        return jdbc.sql("""
                SELECT dirty_revision FROM candidate_target_state
                WHERE target_event_id = :targetId FOR UPDATE
                """).param("targetId", targetEventId).query(Long.class).single();
    }

    @Override
    public Optional<ActiveGeneration> active(UUID targetEventId) {
        var run = jdbc.sql("""
                SELECT run.run_id, run.target_facts_fingerprint,
                       run.config_fingerprint, run.pool_fingerprint, run.search_version
                FROM candidate_target_state state
                JOIN candidate_search_runs run ON run.run_id = state.active_run_id
                WHERE state.target_event_id = :targetId
                """)
                .param("targetId", targetEventId)
                .query((row, number) -> new ActiveGeneration(
                        row.getObject("run_id", UUID.class),
                        new Fingerprint(
                                row.getString("target_facts_fingerprint").strip()),
                        new Fingerprint(row.getString("config_fingerprint").strip()),
                        new Fingerprint(row.getString("pool_fingerprint").strip()),
                        row.getString("search_version"),
                        Map.of()))
                .optional();
        return run.map(value -> new ActiveGeneration(
                value.runId(),
                value.targetFactsFingerprint(),
                value.configFingerprint(),
                value.poolFingerprint(),
                value.searchVersion(),
                selectedEvaluations(value.runId())));
    }

    @Override
    public boolean refreshNeedsManifest(UUID targetEventId) {
        return jdbc.sql("""
                SELECT 1 FROM candidate_target_refresh_requests request
                WHERE request.target_event_id = :targetId
                  AND request.outcome = 'REQUESTED'
                  AND NOT EXISTS (
                      SELECT 1 FROM candidate_search_runs later
                      WHERE later.target_event_id = request.target_event_id
                        AND later.target_generation > request.stale_target_generation
                  )
                LIMIT 1
                """)
                .param("targetId", targetEventId)
                .query(Integer.class)
                .optional()
                .isPresent();
    }

    @Override
    public void replace(Replacement replacement) {
        CandidateSelectionInvariant.check(replacement);
        var selectedCount = replacement.selectedCount();
        var retainedCount = Math.min(
                replacement.auditTopM(), Math.max(0, replacement.ranked().size() - selectedCount));
        jdbc.sql("""
                INSERT INTO candidate_search_runs (
                    run_id, target_event_id, dirty_revision, target_event_facts_version,
                    target_membership_version, target_snapshot_version, target_facts_fingerprint,
                    config_generation, search_version, config_fingerprint, pool_fingerprint,
                    config_snapshot, pool_size_before, pool_size_after, pool_truncated,
                    selected_count, retained_not_selected_count, ineligible_counts,
                    correlation_id, causation_id, claim_source_count, supplemental_source_count, funnel,
                    corpus_watermark
                ) VALUES (
                    :runId, :targetId, :revision, :factsVersion, :membershipVersion,
                    :snapshotVersion, :targetFingerprint, :generation, :searchVersion,
                    :configFingerprint, :poolFingerprint, CAST(:configSnapshot AS JSONB),
                    :poolBefore, :poolAfter, :truncated, :selectedCount, :retainedCount,
                    CAST(:ineligible AS JSONB), :correlationId, :causationId, :claimSourceCount,
                    :supplementalSourceCount, CAST(:funnel AS JSONB), pg_current_wal_lsn()::text
                )
                """)
                .param("runId", replacement.runId())
                .param("targetId", replacement.targetEventId())
                .param("revision", replacement.dirtyRevision())
                .param("factsVersion", replacement.target().eventFactsVersion())
                .param("membershipVersion", replacement.target().membershipVersion())
                .param("snapshotVersion", replacement.target().snapshotVersion())
                .param("targetFingerprint", replacement.target().fingerprint().value())
                .param("generation", replacement.configGeneration())
                .param("searchVersion", replacement.searchVersion())
                .param("configFingerprint", replacement.configFingerprint().value())
                .param("poolFingerprint", replacement.poolFingerprint().value())
                .param("configSnapshot", json(replacement.configSnapshot()))
                .param("poolBefore", replacement.poolSizeBefore())
                .param("poolAfter", replacement.poolSizeAfter())
                .param("truncated", replacement.poolTruncated())
                .param("selectedCount", selectedCount)
                .param("retainedCount", retainedCount)
                .param("ineligible", json(replacement.ineligibleCounts()))
                .param("correlationId", replacement.correlationId())
                .param("causationId", replacement.causationId())
                .param("claimSourceCount", replacement.claimSourceCount())
                .param("supplementalSourceCount", replacement.supplementalSourceCount())
                .param("funnel", json(replacement.funnel()))
                .update();

        var retainedLimit = selectedCount + retainedCount;
        for (int i = 0; i < retainedLimit; i++)
            saveSelection(replacement, replacement.ranked().get(i), i < selectedCount);

        var old = activeCandidates(replacement.targetEventId());
        var now = new LinkedHashMap<UUID, SelectedPair>();
        for (int i = 0; i < selectedCount; i++)
            now.put(
                    replacement.ranked().get(i).source().eventId(),
                    replacement.ranked().get(i));
        for (var entry : now.entrySet()) activate(replacement, entry.getValue(), old.get(entry.getKey()));
        for (var entry : old.entrySet()) if (!now.containsKey(entry.getKey())) stale(replacement, entry.getValue());

        jdbc.sql("""
                UPDATE candidate_target_state SET active_run_id = :runId, updated_at = CURRENT_TIMESTAMP
                WHERE target_event_id = :targetId
                """)
                .param("runId", replacement.runId())
                .param("targetId", replacement.targetEventId())
                .update();
        publishTargetSelectionCompleted(replacement);
    }

    private void saveSelection(Replacement replacement, SelectedPair pair, boolean selected) {
        jdbc.sql("""
                INSERT INTO candidate_selection_results (
                    run_id, source_event_id, target_event_id, selection_status, rank,
                    evaluation_fingerprint, source_event_facts_version,
                    source_membership_version, source_snapshot_version, source_facts_fingerprint,
                    score, temporal_proximity_score, entity_overlap_score, type_compatibility_score,
                    shared_entity_count, time_distance_seconds, reason_codes, origin
                ) VALUES (
                    :runId, :sourceId, :targetId, :status, :rank, :evaluationFingerprint,
                    :sourceVersion, :sourceMembershipVersion, :sourceSnapshotVersion,
                    :sourceFingerprint, :score, :temporal, :entity, :type,
                    :shared, :distance, CAST(:reasons AS JSONB), :origin
                )
                """)
                .param("origin", pair.origin())
                .param("runId", replacement.runId())
                .param("sourceId", pair.source().eventId())
                .param("targetId", replacement.targetEventId())
                .param("status", selected ? "SELECTED" : "NOT_SELECTED")
                .param("rank", pair.rank())
                .param("evaluationFingerprint", pair.evaluationFingerprint().value())
                .param("sourceVersion", pair.source().eventFactsVersion())
                .param("sourceMembershipVersion", pair.source().membershipVersion())
                .param("sourceSnapshotVersion", pair.source().snapshotVersion())
                .param("sourceFingerprint", pair.source().fingerprint().value())
                .param("score", pair.signals().score())
                .param("temporal", pair.signals().temporalProximityScore())
                .param("entity", pair.signals().entityOverlapScore())
                .param("type", pair.signals().typeCompatibilityScore())
                .param("shared", pair.signals().sharedEntityCount())
                .param("distance", pair.signals().timeDistanceSeconds())
                .param("reasons", json(pair.signals().reasonCodes()))
                .update();
        pair.channels()
                .forEach(channel -> jdbc.sql("""
                INSERT INTO candidate_discovery_channels (
                    run_id, source_event_id, target_event_id, channel, channel_version, channel_rank,
                    score_components, quota_decision, reason_codes, material_fingerprint
                ) VALUES (:runId, :sourceId, :targetId, :channel, :version, :rank,
                    CAST(:scores AS JSONB), :quota, CAST(:reasons AS JSONB), :fingerprint)
                """)
                        .param("runId", replacement.runId())
                        .param("sourceId", pair.source().eventId())
                        .param("targetId", replacement.targetEventId())
                        .param("channel", channel.channel())
                        .param("version", channel.channelVersion())
                        .param("rank", channel.rank())
                        .param("scores", json(channel.scoreComponents()))
                        .param("quota", selected ? channel.quotaDecision() : "RETAINED_NOT_SELECTED")
                        .param("reasons", json(channel.reasonCodes()))
                        .param("fingerprint", channel.materialFingerprint().value())
                        .update());
    }

    private void activate(Replacement replacement, SelectedPair pair, ActiveCandidate previous) {
        var sameBusinessKey = previous != null && previous.searchVersion().equals(replacement.searchVersion());
        if (previous != null && !sameBusinessKey) {
            stale(replacement, previous, CandidateRemovalReason.SEARCH_VERSION_CHANGED);
        }
        var candidateId = sameBusinessKey ? previous.candidateId() : UUID.randomUUID();
        var lifecycleVersion = !sameBusinessKey
                ? 1
                : previous.lifecycleVersion()
                        + (previous.evaluationFingerprint().equals(pair.evaluationFingerprint()) ? 0 : 1);
        jdbc.sql("""
                INSERT INTO causal_candidates (
                    candidate_id, source_event_id, target_event_id, search_version, status,
                    active_evaluation_fingerprint, active_run_id, evaluation_run_id,
                    lifecycle_version, activated_at, stale_at
                ) VALUES (:candidateId, :sourceId, :targetId, :searchVersion, 'ACTIVE',
                    :evaluation, :runId, :runId, :lifecycleVersion, CURRENT_TIMESTAMP, NULL)
                ON CONFLICT (source_event_id, target_event_id, search_version) DO UPDATE SET
                    status = 'ACTIVE', active_evaluation_fingerprint = EXCLUDED.active_evaluation_fingerprint,
                    active_run_id = EXCLUDED.active_run_id,
                    evaluation_run_id = CASE WHEN causal_candidates.status <> 'ACTIVE'
                               OR causal_candidates.active_evaluation_fingerprint <> EXCLUDED.active_evaluation_fingerprint
                             THEN EXCLUDED.evaluation_run_id ELSE causal_candidates.evaluation_run_id END,
                    lifecycle_version = causal_candidates.lifecycle_version +
                        CASE
                            WHEN causal_candidates.status = 'ACTIVE'
                             AND causal_candidates.active_evaluation_fingerprint <> EXCLUDED.active_evaluation_fingerprint
                                THEN 2
                            WHEN causal_candidates.status <> 'ACTIVE'
                              OR causal_candidates.active_evaluation_fingerprint <> EXCLUDED.active_evaluation_fingerprint
                                THEN 1
                            ELSE 0
                        END,
                    activated_at = CASE WHEN causal_candidates.status <> 'ACTIVE'
                               OR causal_candidates.active_evaluation_fingerprint <> EXCLUDED.active_evaluation_fingerprint
                             THEN CURRENT_TIMESTAMP ELSE causal_candidates.activated_at END,
                    stale_at = NULL
                """)
                .param("candidateId", candidateId)
                .param("sourceId", pair.source().eventId())
                .param("targetId", replacement.targetEventId())
                .param("searchVersion", replacement.searchVersion())
                .param("evaluation", pair.evaluationFingerprint().value())
                .param("runId", replacement.runId())
                .param("lifecycleVersion", lifecycleVersion)
                .update();
        if (!sameBusinessKey || !previous.evaluationFingerprint().equals(pair.evaluationFingerprint())) {
            if (sameBusinessKey) {
                var reason = previous.configFingerprint().equals(replacement.configFingerprint())
                        ? CandidateRemovalReason.EVENT_FACTS_CHANGED
                        : CandidateRemovalReason.CONFIG_CHANGED;
                publishInvalidated(replacement, previous, reason);
                telemetry.invalidated(reason);
            }
            var current = findActiveCandidate(
                    pair.source().eventId(), replacement.targetEventId(), replacement.searchVersion());
            publishSelected(replacement, pair, current);
        }
    }

    private void stale(Replacement replacement, ActiveCandidate previous) {
        stale(
                replacement,
                previous,
                replacement
                        .removalReasons()
                        .getOrDefault(previous.sourceEventId(), CandidateRemovalReason.NO_LONGER_ELIGIBLE));
    }

    private void stale(Replacement replacement, ActiveCandidate previous, String reason) {
        jdbc.sql("""
                UPDATE causal_candidates SET status = 'STALE', active_evaluation_fingerprint = NULL,
                    active_run_id = NULL, evaluation_run_id = NULL, lifecycle_version = lifecycle_version + 1,
                    stale_at = CURRENT_TIMESTAMP
                WHERE candidate_id = :candidateId AND status = 'ACTIVE'
                """).param("candidateId", previous.candidateId()).update();
        publishInvalidated(replacement, previous, reason);
        telemetry.invalidated(reason);
    }

    private void publishTargetSelectionCompleted(Replacement replacement) {
        var messageId = UUID.randomUUID();
        var manifest = targetSets.load(replacement.runId(), messageId).orElseThrow();
        jdbc.sql("""
                INSERT INTO outbox_events (
                    event_id, aggregate_type, aggregate_id, aggregate_version, event_type, topic,
                    partition_key, correlation_id, causation_id, schema_version, payload,
                    status, attempt_count, available_at, created_at
                ) VALUES (:messageId, 'CAUSAL_CANDIDATE_TARGET_SET', :runId, 1, :eventType, :topic,
                    :partitionKey, :correlationId, :causationId, :schemaVersion, CAST(:payload AS JSONB),
                    'PENDING', 0, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """)
                .param("messageId", messageId)
                .param("runId", replacement.runId())
                .param("eventType", CandidateTargetSet.EVENT_TYPE)
                .param("topic", CandidateTargetSet.TOPIC)
                .param("partitionKey", replacement.targetEventId().toString())
                .param("correlationId", replacement.correlationId())
                .param("causationId", replacement.causationId())
                .param("schemaVersion", CandidateTargetSet.CURRENT_SCHEMA_VERSION)
                .param("payload", json(manifest))
                .update();
    }

    private void publishSelected(Replacement replacement, SelectedPair pair, ActiveCandidate candidate) {
        publishOutbox(
                candidate.candidateId(),
                candidate.lifecycleVersion(),
                "causal-candidate.selected",
                "causal-candidate.selected.v1",
                replacement,
                Map.ofEntries(
                        Map.entry("candidateId", candidate.candidateId()),
                        Map.entry("runId", replacement.runId()),
                        Map.entry("sourceEventId", pair.source().eventId()),
                        Map.entry("targetEventId", replacement.targetEventId()),
                        Map.entry("searchVersion", replacement.searchVersion()),
                        Map.entry("configGeneration", replacement.configGeneration()),
                        Map.entry(
                                "configFingerprint",
                                replacement.configFingerprint().value()),
                        Map.entry(
                                "evaluationFingerprint",
                                pair.evaluationFingerprint().value()),
                        Map.entry("signals", pair.signals()),
                        Map.entry("origin", pair.origin()),
                        Map.entry("sourceEventFactsVersion", pair.source().eventFactsVersion()),
                        Map.entry("sourceMembershipVersion", pair.source().membershipVersion()),
                        Map.entry("sourceSnapshotVersion", pair.source().snapshotVersion()),
                        Map.entry(
                                "targetEventFactsVersion", replacement.target().eventFactsVersion()),
                        Map.entry(
                                "targetMembershipVersion", replacement.target().membershipVersion()),
                        Map.entry("targetSnapshotVersion", replacement.target().snapshotVersion()),
                        Map.entry("lifecycleVersion", candidate.lifecycleVersion()),
                        Map.entry("schemaVersion", 1)));
        telemetry.activated();
    }

    private void publishInvalidated(Replacement replacement, ActiveCandidate candidate, String reason) {
        publishOutbox(
                candidate.candidateId(),
                candidate.lifecycleVersion() + 1,
                "causal-candidate.invalidated",
                "causal-candidate.invalidated.v1",
                replacement,
                Map.ofEntries(
                        Map.entry("candidateId", candidate.candidateId()),
                        Map.entry("runId", candidate.runId()),
                        Map.entry("invalidatedByRunId", replacement.runId()),
                        Map.entry("sourceEventId", candidate.sourceEventId()),
                        Map.entry("targetEventId", replacement.targetEventId()),
                        Map.entry("searchVersion", candidate.searchVersion()),
                        Map.entry("configGeneration", candidate.configGeneration()),
                        Map.entry(
                                "configFingerprint",
                                candidate.configFingerprint().value()),
                        Map.entry("sourceEventFactsVersion", candidate.sourceFactsVersion()),
                        Map.entry("sourceMembershipVersion", candidate.sourceMembershipVersion()),
                        Map.entry("sourceSnapshotVersion", candidate.sourceSnapshotVersion()),
                        Map.entry("targetEventFactsVersion", candidate.targetFactsVersion()),
                        Map.entry("targetMembershipVersion", candidate.targetMembershipVersion()),
                        Map.entry("targetSnapshotVersion", candidate.targetSnapshotVersion()),
                        Map.entry(
                                "evaluationFingerprint",
                                candidate.evaluationFingerprint().value()),
                        Map.entry("reason", reason),
                        Map.entry("lifecycleVersion", candidate.lifecycleVersion() + 1),
                        Map.entry("schemaVersion", 1)));
    }

    private void publishOutbox(
            UUID candidateId,
            long version,
            String eventType,
            String topic,
            Replacement replacement,
            Map<String, Object> payload) {
        var messageId = UUID.randomUUID();
        var envelope = new LinkedHashMap<String, Object>();
        envelope.put("messageId", messageId);
        envelope.put("correlationId", replacement.correlationId());
        envelope.put("causationId", replacement.causationId());
        envelope.putAll(payload);
        jdbc.sql("""
                INSERT INTO outbox_events (
                    event_id, aggregate_type, aggregate_id, aggregate_version, event_type, topic,
                    partition_key, correlation_id, causation_id, schema_version, payload,
                    status, attempt_count, available_at, created_at
                ) VALUES (:messageId, 'CAUSAL_CANDIDATE', :candidateId, :version, :eventType,
                    :topic, :partitionKey, :correlationId, :causationId, 1, CAST(:payload AS JSONB),
                    'PENDING', 0, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """)
                .param("messageId", messageId)
                .param("candidateId", candidateId)
                .param("version", version)
                .param("eventType", eventType)
                .param("topic", topic)
                .param("partitionKey", replacement.targetEventId().toString())
                .param("correlationId", replacement.correlationId())
                .param("causationId", replacement.causationId())
                .param("payload", json(envelope))
                .update();
    }

    private Map<UUID, Fingerprint> selectedEvaluations(UUID runId) {
        var result = new LinkedHashMap<UUID, Fingerprint>();
        jdbc.sql("""
                SELECT source_event_id, evaluation_fingerprint FROM candidate_selection_results
                WHERE run_id = :runId AND selection_status = 'SELECTED'
                """)
                .param("runId", runId)
                .query((row, number) -> Map.entry(
                        row.getObject("source_event_id", UUID.class),
                        new Fingerprint(row.getString("evaluation_fingerprint").strip())))
                .list()
                .forEach(it -> result.put(it.getKey(), it.getValue()));
        return Map.copyOf(result);
    }

    private Map<UUID, ActiveCandidate> activeCandidates(UUID targetId) {
        var result = new LinkedHashMap<UUID, ActiveCandidate>();
        jdbc.sql("""
                SELECT candidate.candidate_id, candidate.source_event_id, candidate.search_version,
                       candidate.active_evaluation_fingerprint, candidate.lifecycle_version,
                       candidate.evaluation_run_id, run.config_generation, run.config_fingerprint,
                       selection.source_event_facts_version, selection.source_membership_version,
                       selection.source_snapshot_version, run.target_event_facts_version,
                       run.target_membership_version, run.target_snapshot_version
                FROM causal_candidates candidate
                JOIN candidate_search_runs run ON run.run_id = candidate.evaluation_run_id
                JOIN candidate_selection_results selection
                  ON selection.run_id = candidate.evaluation_run_id
                 AND selection.source_event_id = candidate.source_event_id
                WHERE candidate.target_event_id = :targetId AND candidate.status = 'ACTIVE'
                """)
                .param("targetId", targetId)
                .query((row, number) -> candidateRow(row))
                .list()
                .forEach(it -> result.put(it.sourceEventId(), it));
        return result;
    }

    private ActiveCandidate findActiveCandidate(UUID sourceId, UUID targetId, String searchVersion) {
        return jdbc.sql("""
                SELECT candidate.candidate_id, candidate.source_event_id, candidate.search_version,
                       candidate.active_evaluation_fingerprint, candidate.lifecycle_version,
                       candidate.evaluation_run_id, run.config_generation, run.config_fingerprint,
                       selection.source_event_facts_version, selection.source_membership_version,
                       selection.source_snapshot_version, run.target_event_facts_version,
                       run.target_membership_version, run.target_snapshot_version
                FROM causal_candidates candidate
                JOIN candidate_search_runs run ON run.run_id = candidate.evaluation_run_id
                JOIN candidate_selection_results selection
                  ON selection.run_id = candidate.evaluation_run_id
                 AND selection.source_event_id = candidate.source_event_id
                WHERE candidate.source_event_id = :sourceId
                  AND candidate.target_event_id = :targetId AND candidate.search_version = :searchVersion
                """)
                .param("sourceId", sourceId)
                .param("targetId", targetId)
                .param("searchVersion", searchVersion)
                .query((row, number) -> candidateRow(row))
                .single();
    }

    private static ActiveCandidate candidateRow(ResultSet row) throws SQLException {
        return new ActiveCandidate(
                row.getObject("candidate_id", UUID.class), row.getObject("source_event_id", UUID.class),
                row.getString("search_version"),
                        new Fingerprint(
                                row.getString("active_evaluation_fingerprint").strip()),
                row.getLong("lifecycle_version"), row.getObject("evaluation_run_id", UUID.class),
                row.getLong("config_generation"),
                        new Fingerprint(row.getString("config_fingerprint").strip()),
                row.getLong("source_event_facts_version"), row.getLong("source_membership_version"),
                row.getLong("source_snapshot_version"), row.getLong("target_event_facts_version"),
                row.getLong("target_membership_version"), row.getLong("target_snapshot_version"));
    }

    private String json(Object value) {
        return objectMapper.valueToTree(value).toString();
    }

    private record ConfigState(long generation, String fingerprint) {}
    /** {@code runId} and all versions describe the run that created the active evaluation. */
    private record ActiveCandidate(
            UUID candidateId,
            UUID sourceEventId,
            String searchVersion,
            Fingerprint evaluationFingerprint,
            long lifecycleVersion,
            UUID runId,
            long configGeneration,
            Fingerprint configFingerprint,
            long sourceFactsVersion,
            long sourceMembershipVersion,
            long sourceSnapshotVersion,
            long targetFactsVersion,
            long targetMembershipVersion,
            long targetSnapshotVersion) {}
}
