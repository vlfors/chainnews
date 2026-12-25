package dev.vlfors.chainnews.candidates.internal.application.ranking;

import dev.vlfors.chainnews.candidates.internal.application.port.CandidatePoolReader;
import dev.vlfors.chainnews.candidates.internal.domain.CandidateEntityRole;
import dev.vlfors.chainnews.candidates.internal.domain.CandidateEventFacts;
import dev.vlfors.chainnews.candidates.internal.domain.CandidateEventType;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class BoundedCandidatePoolTest {
    private final CandidateRankingPolicy ranking = new CandidateRankingPolicy(
            new CandidateRankingPolicy.Settings(
                    Duration.ofDays(30),
                    CandidateEventFacts.TimeGranularity.MONTH,
                    Duration.ofDays(180),
                    .35,
                    .45,
                    .20,
                    .25),
            new CandidateTypePolicy(),
            new CommonEntityPolicy());

    @Test
    void globalLimitTruncatesOnlyEligibleSources() {
        var entity = new UUID(0, 401);
        var target = event(
                9,
                CandidateEventType.INFRASTRUCTURE_FAILURE,
                "2026-02-01T00:00:00Z",
                "2026-02-02T00:00:00Z",
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                entity);
        var near = event(
                1,
                CandidateEventType.NATURAL_DISASTER,
                "2026-01-30T00:00:00Z",
                "2026-01-31T00:00:00Z",
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                entity);
        var far = event(
                2,
                CandidateEventType.NATURAL_DISASTER,
                "2026-01-01T00:00:00Z",
                "2026-01-02T00:00:00Z",
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                entity);
        var ineligible = event(
                3,
                CandidateEventType.LEADERSHIP_CHANGE,
                "2026-01-20T00:00:00Z",
                "2026-01-21T00:00:00Z",
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                entity);
        var pool = new BoundedCandidatePool(
                (ignored, anchor, group, limit) ->
                        List.of(far, near, ineligible).stream().limit(limit).toList(),
                ranking,
                new CommonEntityPolicy(),
                4,
                10,
                1);

        var result = pool.build(target);

        assertThat(result.truncated()).isTrue();
        assertThat(result.sizeBefore()).isEqualTo(3);
        assertThat(result.sources()).extracting(CandidateEventFacts::eventId).containsExactly(near.eventId());
        assertThat(result.ineligibleCounts()).doesNotContainKey("INCOMPATIBLE_TYPE");
        assertThat(ranking.evaluate(ineligible, target).signals().reasonCodes())
                .contains(CandidateRankingPolicy.TYPE_COMPATIBILITY_LOW);
    }

    @Test
    void hubThresholdMarksHighFanOutTargetEntitiesAndZeroDisablesIt() {
        var entity = new UUID(0, 403);
        var target = event(
                9,
                CandidateEventType.INFRASTRUCTURE_FAILURE,
                "2026-02-01T00:00:00Z",
                "2026-02-02T00:00:00Z",
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                entity);
        var asked = new ArrayList<Integer>();
        var reader = new CandidatePoolReader() {
            @Override
            public List<CandidateEventFacts> findSources(CandidateEventFacts t, UUID anchor, String group, int limit) {
                return List.of();
            }

            @Override
            public Set<UUID> highFanOutEntities(Collection<UUID> ids, int threshold) {
                asked.add(threshold);
                return Set.copyOf(ids);
            }
        };

        var withHubs = new BoundedCandidatePool(reader, ranking, new CommonEntityPolicy(), 4, 10, 5, 25).build(target);
        var without = new BoundedCandidatePool(reader, ranking, new CommonEntityPolicy(), 4, 10, 5, 0).build(target);

        assertThat(withHubs.hubs()).containsExactly(entity);
        assertThat(without.hubs()).isEmpty();
        assertThat(asked)
                .as("the reader is asked only when the threshold is on")
                .containsExactly(25);
    }

    @Test
    void provisionalAnchorsAreSearchedOnlyWhenEnabledAndWithinTheirQuota() {
        var anchoredRanking = new CandidateRankingPolicy(
                new CandidateRankingPolicy.Settings(
                        Duration.ofDays(30),
                        CandidateEventFacts.TimeGranularity.MONTH,
                        Duration.ofDays(180),
                        .35,
                        .45,
                        .20,
                        .25,
                        true),
                new CandidateTypePolicy(),
                new CommonEntityPolicy());
        var entities = new ArrayList<CandidateEventFacts.EntityFact>();
        for (var index = 0; index < 4; index++) {
            entities.add(new CandidateEventFacts.EntityFact(new UUID(5, index), "key-" + index, 1, "COMPANY", true));
        }
        var target = new CandidateEventFacts(
                new UUID(0, 9),
                1,
                1,
                1,
                CandidateEventType.ACQUISITION,
                Instant.parse("2026-02-01T00:00:00Z"),
                Instant.parse("2026-02-02T00:00:00Z"),
                CandidateEventFacts.TimeGranularity.DAY,
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                CandidateEventFacts.ConsistencyStatus.CONSISTENT,
                CandidateEventFacts.IdentityStatus.PROVISIONAL,
                entities);
        var searched = new ArrayList<UUID>();
        var reader = new CandidatePoolReader() {
            @Override
            public List<CandidateEventFacts> findSources(CandidateEventFacts t, UUID anchor, String group, int limit) {
                return List.of();
            }

            @Override
            public List<CandidateEventFacts> findSourcesByProvisionalAnchor(
                    CandidateEventFacts t, UUID anchor, int limit) {
                searched.add(anchor);
                return List.of();
            }
        };

        new BoundedCandidatePool(reader, anchoredRanking, new CommonEntityPolicy(), 4, 10, 5, 0, 2).build(target);
        new BoundedCandidatePool(reader, ranking, new CommonEntityPolicy(), 4, 10, 5, 0, 2).build(target);

        assertThat(searched).as("quota 2 with the flag on, nothing with it off").hasSize(2);
    }

    @Test
    void lowTypeCompatibilitySourcesRemainEligibleAndDoNotCountAsTruncation() {
        var entity = new UUID(0, 402);
        var target = event(
                9,
                CandidateEventType.INFRASTRUCTURE_FAILURE,
                "2026-02-01T00:00:00Z",
                "2026-02-02T00:00:00Z",
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                entity);
        var eligible = event(
                1,
                CandidateEventType.NATURAL_DISASTER,
                "2026-01-20T00:00:00Z",
                "2026-01-21T00:00:00Z",
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                entity);
        var ineligible = event(
                2,
                CandidateEventType.LEADERSHIP_CHANGE,
                "2026-01-20T00:00:00Z",
                "2026-01-21T00:00:00Z",
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                entity);
        CandidatePoolReader reader = (ignored, anchor, group, limit) -> List.of(eligible, ineligible);
        var pool = new BoundedCandidatePool(reader, ranking, new CommonEntityPolicy(), 4, 10, 5);

        var result = pool.build(target);

        assertThat(result.truncated()).isFalse();
        assertThat(result.sizeBefore()).isEqualTo(2);
        assertThat(result.sizeAfter()).isEqualTo(2);
        assertThat(result.sources())
                .anySatisfy(source -> assertThat(
                                ranking.evaluate(source, target).signals().reasonCodes())
                        .contains(CandidateRankingPolicy.TYPE_COMPATIBILITY_LOW));
    }

    @Test
    void entityThatIsCommonInAnyTargetRoleIsAnchoredAfterRegularEntities() {
        var multiRole = new UUID(0, 403);
        var regular = new UUID(0, 404);
        var target = new CandidateEventFacts(
                new UUID(0, 9),
                1,
                1,
                1,
                CandidateEventType.INFRASTRUCTURE_FAILURE,
                Instant.parse("2026-02-01T00:00:00Z"),
                Instant.parse("2026-02-02T00:00:00Z"),
                CandidateEventFacts.TimeGranularity.DAY,
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                CandidateEventFacts.ConsistencyStatus.CONSISTENT,
                CandidateEventFacts.IdentityStatus.CONFIRMED,
                List.of(
                        new CandidateEventFacts.EntityFact(
                                multiRole, "0".repeat(64), 1, CandidateEntityRole.FACILITY, false),
                        new CandidateEventFacts.EntityFact(
                                multiRole, "0".repeat(64), 1, CandidateEntityRole.LOCATION, false),
                        new CandidateEventFacts.EntityFact(
                                regular, "f".repeat(64), 1, CandidateEntityRole.OPERATOR, false)));
        var requested = new ArrayList<UUID>();
        CandidatePoolReader reader = (ignored, anchor, group, limit) -> {
            requested.add(anchor);
            return List.of();
        };

        new BoundedCandidatePool(reader, ranking, new CommonEntityPolicy(), 1, 10, 5).build(target);

        assertThat(requested).containsExactly(regular);
    }

    @Test
    void funnelCountsEveryStageAndNamesTheOneThatEmptiedThePool() {
        var entity = new UUID(0, 405);
        var target = event(
                9,
                CandidateEventType.INFRASTRUCTURE_FAILURE,
                "2026-02-01T00:00:00Z",
                "2026-02-02T00:00:00Z",
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                entity);
        var eligible = event(
                1,
                CandidateEventType.NATURAL_DISASTER,
                "2026-01-20T00:00:00Z",
                "2026-01-21T00:00:00Z",
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                entity);
        var lowCompatibility = event(
                2,
                CandidateEventType.LEADERSHIP_CHANGE,
                "2026-01-20T00:00:00Z",
                "2026-01-21T00:00:00Z",
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                entity);
        var rejected = new CandidateEventFacts(
                lowCompatibility.eventId(),
                lowCompatibility.eventFactsVersion(),
                lowCompatibility.membershipVersion(),
                lowCompatibility.snapshotVersion(),
                lowCompatibility.eventType(),
                lowCompatibility.timeStart(),
                lowCompatibility.timeEndExclusive(),
                lowCompatibility.timeGranularity(),
                lowCompatibility.lifecycleStatus(),
                CandidateEventFacts.ConsistencyStatus.INCONSISTENT,
                lowCompatibility.identityStatus(),
                lowCompatibility.entities());

        var found = new BoundedCandidatePool(
                        reader(Map.of("PASSED", 3L, "MISSING_TIME", 4L), List.of(eligible, rejected)),
                        ranking,
                        new CommonEntityPolicy(),
                        4,
                        2,
                        5)
                .build(target)
                .funnel();
        assertThat(found.emptiedAt()).isNull();
        assertThat(found.counts())
                .containsEntry("anchors.confirmed", 1L)
                .containsEntry("anchors.provisional", 0L)
                .containsEntry("sql.PASSED", 3L)
                .containsEntry("sql.MISSING_TIME", 4L)
                .containsEntry("sql.perAnchorLimitDropped", 1L)
                .containsEntry("pool.union", 2L)
                .containsEntry("policy.ineligible", 1L)
                .containsEntry("policy.eligible", 1L)
                .containsEntry("pool.afterTruncation", 1L);

        assertThat(emptiedAt(target, Map.of(), List.of())).isEqualTo("NO_SHARED_SOURCES");
        assertThat(emptiedAt(target, Map.of("MISSING_TIME", 2L), List.of())).isEqualTo("SQL_PREFILTER");
        assertThat(emptiedAt(target, Map.of("PASSED", 1L), List.of(rejected))).isEqualTo("POLICY");
        var noTime = new CandidateEventFacts(
                target.eventId(),
                1,
                1,
                1,
                target.eventType(),
                null,
                null,
                CandidateEventFacts.TimeGranularity.UNKNOWN,
                target.lifecycleStatus(),
                target.consistencyStatus(),
                target.identityStatus(),
                target.entities());
        assertThat(emptiedAt(noTime, Map.of(), List.of())).isEqualTo("TARGET_MISSING_TIME");
        var noEntities = new CandidateEventFacts(
                target.eventId(),
                1,
                1,
                1,
                target.eventType(),
                target.timeStart(),
                target.timeEndExclusive(),
                target.timeGranularity(),
                target.lifecycleStatus(),
                target.consistencyStatus(),
                target.identityStatus(),
                List.of());
        assertThat(emptiedAt(noEntities, Map.of(), List.of())).isEqualTo("NO_ANCHORS");
    }

    private String emptiedAt(CandidateEventFacts target, Map<String, Long> sql, List<CandidateEventFacts> sources) {
        return new BoundedCandidatePool(reader(sql, sources), ranking, new CommonEntityPolicy(), 4, 10, 5)
                .build(target)
                .funnel()
                .emptiedAt();
    }

    private static CandidatePoolReader reader(Map<String, Long> sql, List<CandidateEventFacts> sources) {
        return new CandidatePoolReader() {
            @Override
            public List<CandidateEventFacts> findSources(CandidateEventFacts t, UUID anchor, String group, int limit) {
                return sources;
            }

            @Override
            public Map<String, Long> funnel(CandidateEventFacts t, UUID anchor, String group, boolean provisional) {
                return sql;
            }
        };
    }

    private static CandidateEventFacts event(
            long id,
            CandidateEventType type,
            String start,
            String end,
            CandidateEventFacts.LifecycleStatus lifecycle,
            UUID entity) {
        return new CandidateEventFacts(
                new UUID(0, id),
                1,
                1,
                1,
                type,
                Instant.parse(start),
                Instant.parse(end),
                CandidateEventFacts.TimeGranularity.DAY,
                lifecycle,
                CandidateEventFacts.ConsistencyStatus.CONSISTENT,
                CandidateEventFacts.IdentityStatus.CONFIRMED,
                List.of(new CandidateEventFacts.EntityFact(
                        entity, "a".repeat(64), 1, CandidateEntityRole.ASSET, false)));
    }
}
