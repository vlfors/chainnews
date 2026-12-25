package dev.vlfors.chainnews.candidates.internal.adapter.persistence;

import dev.vlfors.chainnews.candidates.internal.domain.CandidateSignals;
import dev.vlfors.chainnews.candidates.internal.domain.DiscoveryChannel;
import dev.vlfors.chainnews.candidates.internal.domain.Fingerprint;
import dev.vlfors.chainnews.candidates.targetsets.CandidatePairSignals;
import dev.vlfors.chainnews.candidates.targetsets.CandidateDiscoveryChannel;
import dev.vlfors.chainnews.candidates.targetsets.CandidateTargetSet;
import dev.vlfors.chainnews.candidates.targetsets.CandidateTargetSetPair;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Builds the authoritative manifest of a run from the stored run, its SELECTED results and
 * the candidates it activated. The online manifest and the paged export both use it, so
 * their payloads are identical.
 */
@Component
class CandidateTargetSetLoader {
    private static final TypeReference<List<String>> CODES = new TypeReference<>() {};
    private final JdbcClient jdbc;
    private final ObjectMapper objectMapper;

    CandidateTargetSetLoader(JdbcClient jdbc, ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
    }

    Optional<CandidateTargetSet> load(UUID runId, UUID messageId) {
        return jdbc.sql("""
                SELECT run_id, target_generation, dirty_revision, target_event_id, target_event_facts_version,
                       target_membership_version, target_snapshot_version, search_version, config_generation,
                       config_fingerprint, correlation_id, causation_id
                FROM candidate_search_runs WHERE run_id = :runId
                """)
                .param("runId", runId)
                .query((row, number) -> new RunRow(
                        row.getObject("run_id", UUID.class), row.getLong("target_generation"),
                        row.getLong("dirty_revision"), row.getObject("target_event_id", UUID.class),
                        row.getLong("target_event_facts_version"), row.getLong("target_membership_version"),
                        row.getLong("target_snapshot_version"), row.getString("search_version"),
                        row.getLong("config_generation"),
                                row.getString("config_fingerprint").strip(),
                        row.getObject("correlation_id", UUID.class), row.getObject("causation_id", UUID.class)))
                .optional()
                .map(run -> {
                    var pairs = pairs(run);
                    return new CandidateTargetSet(
                            messageId,
                            run.runId(),
                            run.targetGeneration(),
                            run.dirtyRevision(),
                            run.targetEventId(),
                            run.targetFactsVersion(),
                            run.targetMembershipVersion(),
                            run.targetSnapshotVersion(),
                            run.searchVersion(),
                            run.configGeneration(),
                            run.configFingerprint(),
                            pairs,
                            pairs.size(),
                            CandidateTargetSet.selectedSetFingerprint(
                                    run.targetFactsVersion(), run.targetMembershipVersion(), pairs),
                            run.correlationId(),
                            run.causationId(),
                            CandidateTargetSet.CURRENT_SCHEMA_VERSION);
                });
    }

    private List<CandidateTargetSetPair> pairs(RunRow run) {
        var channelsBySource = loadSelectedChannels(run.runId());
        return jdbc.sql("""
                SELECT candidate.candidate_id, candidate.lifecycle_version, selection.source_event_id,
                       selection.evaluation_fingerprint, selection.rank, selection.source_event_facts_version,
                       selection.source_membership_version, selection.source_snapshot_version,
                       selection.source_facts_fingerprint, selection.score, selection.temporal_proximity_score,
                       selection.entity_overlap_score, selection.type_compatibility_score,
                       selection.shared_entity_count, selection.time_distance_seconds,
                       selection.reason_codes::text AS reason_codes, selection.origin
                FROM candidate_selection_results selection
                JOIN causal_candidates candidate
                  ON candidate.source_event_id = selection.source_event_id
                 AND candidate.target_event_id = selection.target_event_id
                 AND candidate.search_version = :searchVersion
                WHERE selection.run_id = :runId AND selection.selection_status = 'SELECTED'
                ORDER BY selection.rank, selection.source_event_id
                """)
                .param("runId", run.runId())
                .param("searchVersion", run.searchVersion())
                .query((row, number) -> {
                    var sourceId = row.getObject("source_event_id", UUID.class);
                    var fingerprint = row.getString("evaluation_fingerprint").strip();
                    var rank = row.getInt("rank");
                    var origin = row.getString("origin");
                    var signals = new CandidatePairSignals(
                            row.getDouble("score"),
                            row.getDouble("temporal_proximity_score"),
                            row.getDouble("entity_overlap_score"),
                            row.getDouble("type_compatibility_score"),
                            row.getInt("shared_entity_count"),
                            row.getLong("time_distance_seconds"),
                            objectMapper.readValue(row.getString("reason_codes"), CODES));
                    var channels = channelsBySource.get(sourceId);
                    if (channels == null) channels = legacyChannels(origin, rank, signals, fingerprint);
                    return new CandidateTargetSetPair(
                            row.getObject("candidate_id", UUID.class),
                            sourceId,
                            row.getLong("lifecycle_version"),
                            fingerprint,
                            rank,
                            row.getLong("source_event_facts_version"),
                            row.getLong("source_membership_version"),
                            row.getLong("source_snapshot_version"),
                            row.getString("source_facts_fingerprint").strip(),
                            signals,
                            origin,
                            channels);
                })
                .list();
    }

    private Map<UUID, List<CandidateDiscoveryChannel>> loadSelectedChannels(UUID runId) {
        return jdbc
                .sql("""
                SELECT discovery.source_event_id, discovery.channel, discovery.channel_version, discovery.channel_rank,
                       discovery.score_components::text AS scores, discovery.quota_decision,
                       discovery.reason_codes::text AS reasons, discovery.material_fingerprint
                FROM candidate_discovery_channels discovery
                JOIN candidate_selection_results selection USING (run_id, source_event_id)
                WHERE discovery.run_id = :runId AND selection.selection_status = 'SELECTED'
                ORDER BY discovery.source_event_id, discovery.channel, discovery.channel_version
                """)
                .param("runId", runId)
                .query((row, number) -> new ChannelRow(
                        row.getObject("source_event_id", UUID.class),
                        new CandidateDiscoveryChannel(
                                row.getString("channel"),
                                row.getString("channel_version"),
                                row.getInt("channel_rank"),
                                objectMapper.readValue(row.getString("scores"), CandidatePairSignals.class),
                                row.getString("quota_decision"),
                                objectMapper.readValue(row.getString("reasons"), CODES),
                                row.getString("material_fingerprint").strip())))
                .list()
                .stream()
                .collect(Collectors.groupingBy(
                        ChannelRow::sourceId, Collectors.mapping(ChannelRow::channel, Collectors.toList())));
    }

    private static List<CandidateDiscoveryChannel> legacyChannels(
            String origin, int rank, CandidatePairSignals signals, String evaluationFingerprint) {
        var internalSignals = new CandidateSignals(
                signals.temporalProximityScore(),
                signals.entityOverlapScore(),
                signals.typeCompatibilityScore(),
                signals.sharedEntityCount(),
                signals.timeDistanceSeconds(),
                signals.score(),
                signals.reasonCodes());
        return DiscoveryChannel.legacyAll(origin, rank, internalSignals, new Fingerprint(evaluationFingerprint), true)
                .stream()
                .map(channel -> new CandidateDiscoveryChannel(
                        channel.channel(),
                        channel.channelVersion(),
                        channel.rank(),
                        signals,
                        channel.quotaDecision(),
                        channel.reasonCodes(),
                        channel.materialFingerprint().value()))
                .toList();
    }

    private record RunRow(
            UUID runId,
            long targetGeneration,
            long dirtyRevision,
            UUID targetEventId,
            long targetFactsVersion,
            long targetMembershipVersion,
            long targetSnapshotVersion,
            String searchVersion,
            long configGeneration,
            String configFingerprint,
            UUID correlationId,
            UUID causationId) {}

    private record ChannelRow(UUID sourceId, CandidateDiscoveryChannel channel) {}
}
