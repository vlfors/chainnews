package dev.vlfors.chainnews.candidates.internal.adapter.persistence;

import dev.vlfors.chainnews.candidates.internal.application.port.CandidateEventFactsStore;
import dev.vlfors.chainnews.candidates.internal.application.port.CandidatePoolReader;
import dev.vlfors.chainnews.candidates.internal.application.ranking.CandidateRankingPolicy;
import dev.vlfors.chainnews.candidates.internal.application.ranking.CandidateTypePolicy;
import dev.vlfors.chainnews.candidates.internal.domain.CandidateEntityRole;
import dev.vlfors.chainnews.candidates.internal.domain.CandidateEventFacts;
import dev.vlfors.chainnews.candidates.internal.domain.CandidateEventType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.Types;
import java.time.Duration;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import dev.vlfors.chainnews.candidates.internal.adapter.configuration.CandidateSearchProperties;

@Repository
class JdbcCandidatePoolReader implements CandidatePoolReader {
    private final JdbcClient jdbc;
    private final CandidateEventFactsStore factsStore;
    private final CandidateTypePolicy typePolicy;
    private final Duration window;
    private final Duration maxOngoingSourceAge;
    private final List<String> allowedGranularities;

    JdbcCandidatePoolReader(
            JdbcClient jdbc,
            CandidateEventFactsStore factsStore,
            CandidateTypePolicy typePolicy,
            CandidateSearchProperties properties) {
        this.jdbc = jdbc;
        this.factsStore = factsStore;
        this.typePolicy = typePolicy;
        this.window = properties.window();
        this.maxOngoingSourceAge = properties.maxOngoingSourceAge();
        this.allowedGranularities =
                allowedGranularities(CandidateEventFacts.TimeGranularity.valueOf(properties.maxTimeGranularity()));
    }

    @Override
    public List<CandidateEventFacts> findSources(
            CandidateEventFacts target, UUID anchorEntityId, String anchorGroupKey, int limit) {
        return sources(target, anchorEntityId, anchorGroupKey, false, limit);
    }

    @Override
    public List<CandidateEventFacts> findSourcesByProvisionalAnchor(
            CandidateEventFacts target, UUID anchorEntityId, int limit) {
        return sources(target, anchorEntityId, null, true, limit);
    }

    @Override
    public List<CandidateEventFacts> findUnknownTimeSources(
            CandidateEventFacts target, UUID anchorEntityId, String anchorGroupKey, int limit) {
        if (limit <= 0) return List.of();
        var ids = jdbc.sql("""
                SELECT DISTINCT source.event_id
                FROM candidate_event_facts source
                JOIN candidate_event_entities anchor ON anchor.event_id = source.event_id
                WHERE (anchor.entity_id = :anchorId
                       OR (CAST(:anchorGroupKey AS TEXT) IS NOT NULL AND anchor.anchor_group_key = :anchorGroupKey))
                  AND NOT anchor.provisional
                  AND anchor.entity_role IN (:allowedRoles)
                  AND source.event_id <> :targetId
                  AND source.consistency_status = 'CONSISTENT'
                  AND source.lifecycle_status IN ('OCCURRED', 'ONGOING')
                  AND source.temporal_contract_version = 2
                  AND source.temporal_kind IN ('UNKNOWN', 'OBSERVATION_TIME', 'RELATIVE_ORDER')
                  AND source.time_start IS NULL
                ORDER BY source.event_id
                LIMIT :limit
                """)
                .param("anchorId", anchorEntityId)
                .param("anchorGroupKey", anchorGroupKey, Types.VARCHAR)
                .param("targetId", target.eventId())
                .param("allowedRoles", CandidateEntityRole.allowedNames())
                .param("limit", limit)
                .query((row, number) -> row.getObject("event_id", UUID.class))
                .list();
        return ids.stream().map(factsStore::find).flatMap(Optional::stream).toList();
    }

    private List<CandidateEventFacts> sources(
            CandidateEventFacts target,
            UUID anchorEntityId,
            String anchorGroupKey,
            boolean provisionalAnchor,
            int limit) {
        if (target.timeStart() == null) return List.of();
        var caseExpression = typeScoreCase(target.eventType());
        var ids = jdbc.sql("""
                SELECT DISTINCT source.event_id,
                       (CASE source.canonical_type
                """ + caseExpression + """
                        ELSE :unknownTypeScore END) AS type_score,
                       CASE WHEN source.lifecycle_status = 'ONGOING'
                            THEN LEAST(1.0, EXTRACT(EPOCH FROM (:targetStart - source.time_start)) / :ongoingSeconds)
                            ELSE LEAST(1.0, GREATEST(0, EXTRACT(EPOCH FROM (:targetStart - source.time_end_exclusive)))
                                 / :windowSeconds)
                       END AS distance_rank
                FROM candidate_event_facts source
                JOIN candidate_event_entities anchor ON anchor.event_id = source.event_id
                WHERE (anchor.entity_id = :anchorId
                       OR (CAST(:anchorGroupKey AS TEXT) IS NOT NULL AND anchor.anchor_group_key = :anchorGroupKey))
                  AND anchor.provisional = :provisionalAnchor
                  AND anchor.entity_role IN (:allowedRoles)
                  AND source.event_id <> :targetId
                  AND source.consistency_status = 'CONSISTENT'
                  AND source.lifecycle_status IN ('OCCURRED', 'ONGOING')
                  AND source.time_start IS NOT NULL AND source.time_start <= :targetStart
                  AND source.time_granularity IN (:allowedGranularities)
                  AND (
                      (source.lifecycle_status = 'OCCURRED'
                       AND source.time_end_exclusive IS NOT NULL
                       AND GREATEST(0, EXTRACT(EPOCH FROM (:targetStart - source.time_end_exclusive))) <= :windowSeconds)
                      OR
                      (source.lifecycle_status = 'ONGOING'
                       AND EXTRACT(EPOCH FROM (:targetStart - source.time_start)) <= :ongoingSeconds)
                  )
                ORDER BY type_score DESC, distance_rank ASC, source.event_id ASC
                LIMIT :limit
                """)
                .param("anchorId", anchorEntityId)
                .param("anchorGroupKey", anchorGroupKey, Types.VARCHAR)
                .param("provisionalAnchor", provisionalAnchor)
                .param("targetId", target.eventId())
                .param("allowedRoles", CandidateEntityRole.allowedNames())
                .param("allowedGranularities", allowedGranularities)
                .param("targetStart", target.timeStart().atOffset(ZoneOffset.UTC))
                .param("windowSeconds", window.toSeconds())
                .param("ongoingSeconds", maxOngoingSourceAge.toSeconds())
                .param("unknownTypeScore", unknownTypeFallback(target))
                .param("limit", limit)
                .query((row, number) -> row.getObject("event_id", UUID.class))
                .list();
        return ids.stream().map(factsStore::find).flatMap(Optional::stream).toList();
    }

    /**
     * Same anchor match and filters as {@link #sources}, in the same order, but counting instead of selecting:
     * all filters depend on the source event only, so one reason per source.
     */
    @Override
    public Map<String, Long> funnel(
            CandidateEventFacts target, UUID anchorEntityId, String anchorGroupKey, boolean provisionalAnchor) {
        if (target.timeStart() == null) return Map.of();
        var caseExpression = typeScoreCase(target.eventType());
        var result = new TreeMap<String, Long>();
        jdbc.sql("""
                SELECT reason, count(*) AS sources FROM (
                    SELECT CASE
                        WHEN NOT bool_or(anchor.entity_role IN (:allowedRoles)) THEN 'ANCHOR_ROLE'
                        WHEN source.consistency_status <> 'CONSISTENT' THEN 'SOURCE_INCONSISTENT'
                        WHEN source.lifecycle_status NOT IN ('OCCURRED', 'ONGOING') THEN 'SOURCE_LIFECYCLE'
                        WHEN source.time_start IS NULL THEN 'MISSING_TIME'
                        WHEN source.time_start > :targetStart THEN 'SOURCE_AFTER_TARGET'
                        WHEN source.time_granularity NOT IN (:allowedGranularities) THEN 'TIME_GRANULARITY'
                        WHEN NOT (
                            (source.lifecycle_status = 'OCCURRED'
                             AND source.time_end_exclusive IS NOT NULL
                             AND GREATEST(0, EXTRACT(EPOCH FROM (:targetStart - source.time_end_exclusive))) <= :windowSeconds)
                            OR
                            (source.lifecycle_status = 'ONGOING'
                             AND EXTRACT(EPOCH FROM (:targetStart - source.time_start)) <= :ongoingSeconds)
                        ) THEN 'OUTSIDE_TIME_WINDOW'
                        ELSE 'PASSED' END AS reason
                    FROM candidate_event_facts source
                    JOIN candidate_event_entities anchor ON anchor.event_id = source.event_id
                    WHERE (anchor.entity_id = :anchorId
                           OR (CAST(:anchorGroupKey AS TEXT) IS NOT NULL AND anchor.anchor_group_key = :anchorGroupKey))
                      AND anchor.provisional = :provisionalAnchor
                      AND source.event_id <> :targetId
                    GROUP BY source.event_id
                ) per_source
                GROUP BY reason
                """)
                .param("anchorId", anchorEntityId)
                .param("anchorGroupKey", anchorGroupKey, Types.VARCHAR)
                .param("provisionalAnchor", provisionalAnchor)
                .param("targetId", target.eventId())
                .param("allowedRoles", CandidateEntityRole.allowedNames())
                .param("allowedGranularities", allowedGranularities)
                .param("targetStart", target.timeStart().atOffset(ZoneOffset.UTC))
                .param("windowSeconds", window.toSeconds())
                .param("ongoingSeconds", maxOngoingSourceAge.toSeconds())
                .param("unknownTypeScore", unknownTypeFallback(target))
                .query((row, number) -> result.put(row.getString("reason"), row.getLong("sources")))
                .list();
        return result;
    }

    @Override
    public Set<UUID> highFanOutEntities(Collection<UUID> entityIds, int threshold) {
        if (entityIds.isEmpty() || threshold <= 0) return Set.of();
        return Set.copyOf(jdbc.sql("""
                SELECT entity_id FROM candidate_event_entities
                WHERE entity_id IN (:ids) AND NOT provisional
                GROUP BY entity_id HAVING count(DISTINCT event_id) >= :threshold
                """)
                .param("ids", Set.copyOf(entityIds))
                .param("threshold", threshold)
                .query(UUID.class)
                .list());
    }

    /** Granularities not coarser than the limit, so ineligible sources never consume the per-anchor limit. */
    private static List<String> allowedGranularities(CandidateEventFacts.TimeGranularity max) {
        return Arrays.stream(CandidateEventFacts.TimeGranularity.values())
                .filter(it -> it.ordinal() <= max.ordinal())
                .map(Enum::name)
                .toList();
    }

    private String typeScoreCase(CandidateEventType target) {
        var result = new StringBuilder();
        for (var source : CandidateEventType.values()) {
            result.append(" WHEN '")
                    .append(source.name())
                    .append("' THEN ")
                    .append(
                            target == null
                                    ? CandidateRankingPolicy.UNKNOWN_TYPE_SCORE
                                    : typePolicy.score(source, target));
        }
        return result.toString();
    }

    private static double unknownTypeFallback(CandidateEventFacts target) {
        return CandidateRankingPolicy.UNKNOWN_TYPE_SCORE;
    }
}
