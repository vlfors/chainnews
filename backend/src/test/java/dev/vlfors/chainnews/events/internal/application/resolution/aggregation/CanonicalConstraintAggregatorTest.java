package dev.vlfors.chainnews.events.internal.application.resolution.aggregation;

import dev.vlfors.chainnews.events.internal.application.extraction.EventArgumentRole;
import dev.vlfors.chainnews.events.internal.application.extraction.EventTimeKind;
import dev.vlfors.chainnews.events.internal.application.extraction.EventType;
import dev.vlfors.chainnews.events.internal.application.extraction.TimeGranularity;
import dev.vlfors.chainnews.events.internal.application.resolution.time.CanonicalTimeInterval;
import dev.vlfors.chainnews.events.internal.application.resolution.time.NormalizedEventTime;
import dev.vlfors.chainnews.events.internal.application.resolution.verification.ConfirmedIdentityFacts;
import dev.vlfors.chainnews.events.internal.application.resolution.verification.EventConsistencyStatus;
import dev.vlfors.chainnews.events.internal.application.resolution.verification.EventLifecycleStatus;
import dev.vlfors.chainnews.events.internal.application.resolution.verification.MentionResolutionFacts;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static dev.vlfors.chainnews.events.internal.application.extraction.EventArgumentRole.BUYER;
import static dev.vlfors.chainnews.events.internal.application.extraction.EventArgumentRole.ORGANIZATION;
import static dev.vlfors.chainnews.events.internal.application.extraction.EventArgumentRole.SELLER;
import static dev.vlfors.chainnews.events.internal.application.extraction.EventArgumentRole.TARGET;
import static dev.vlfors.chainnews.events.internal.application.resolution.aggregation.CanonicalConstraintConflict.DISJOINT_TIME_INTERVALS;
import static dev.vlfors.chainnews.events.internal.application.resolution.aggregation.CanonicalConstraintConflict.MISSING_SOURCE_FACTS;
import static dev.vlfors.chainnews.events.internal.application.resolution.aggregation.CanonicalConstraintConflict.REQUIRED_PARTICIPANT_CONFLICT;
import static org.assertj.core.api.Assertions.assertThat;

class CanonicalConstraintAggregatorTest {

    private static final UUID BUYER_ID = new UUID(0, 1);
    private static final UUID TARGET_ID = new UUID(0, 2);

    private final CanonicalConstraintAggregator aggregator = new CanonicalConstraintAggregator();

    @Test
    void representsAnEventWithNoActiveMentionsAsInconsistent() {
        var result = aggregator.aggregate(EventType.ACQUISITION, Set.of(), 0);

        assertThat(result.sourceMentionCount()).isZero();
        assertThat(result.consistencyStatus()).isEqualTo(EventConsistencyStatus.INCONSISTENT);
        assertThat(result.conflicts()).containsExactly(MISSING_SOURCE_FACTS);
    }

    @Test
    void unionsIdentitiesAndIntersectsCompatibleTimeEvidence() {
        var sellerId = new UUID(0, 3);

        var result = aggregator.aggregate(
                EventType.ACQUISITION,
                Set.of(
                        facts(
                                "2026-10-24T00:00:00Z",
                                "2026-10-26T00:00:00Z",
                                Map.of(BUYER, Set.of(BUYER_ID), TARGET, Set.of(TARGET_ID))),
                        facts(
                                "2026-10-25T00:00:00Z",
                                "2026-10-27T00:00:00Z",
                                Map.of(BUYER, Set.of(BUYER_ID), TARGET, Set.of(TARGET_ID), SELLER, Set.of(sellerId)))),
                2);

        assertThat(result.consistencyStatus()).isEqualTo(EventConsistencyStatus.CONSISTENT);
        assertThat(result.conflicts()).isEmpty();
        assertThat(result.sourceMentionCount()).isEqualTo(2);
        assertThat(result.time().interval())
                .contains(new CanonicalTimeInterval(
                        Instant.parse("2026-10-25T00:00:00Z"), Instant.parse("2026-10-26T00:00:00Z")));
        assertThat(result.identities().participantIds(SELLER)).containsExactly(sellerId);
    }

    @Test
    void intersectsTimeAcrossComparableNormalizationVersions() {
        var result = aggregator.aggregate(
                EventType.ACQUISITION,
                Set.of(
                        facts("2026-10-24T00:00:00Z", "2026-10-26T00:00:00Z", "event-time-normalization-v1"),
                        facts("2026-10-25T00:00:00Z", "2026-10-27T00:00:00Z", "event-time-normalization-v2")),
                2);

        assertThat(result.conflicts()).isEmpty();
        assertThat(result.time().normalizationVersion()).isEqualTo("event-time-normalization-v2");
        assertThat(result.time().interval())
                .contains(new CanonicalTimeInterval(
                        Instant.parse("2026-10-25T00:00:00Z"), Instant.parse("2026-10-26T00:00:00Z")));
    }

    @Test
    void marksIncomparableTimeNormalizationVersionsAsConflict() {
        var result = aggregator.aggregate(
                EventType.ACQUISITION,
                Set.of(
                        facts("2026-10-24T00:00:00Z", "2026-10-26T00:00:00Z", "event-time-normalization-v1"),
                        facts("2026-10-25T00:00:00Z", "2026-10-27T00:00:00Z", "event-time-normalization-incompatible")),
                2);

        assertThat(result.conflicts()).contains(CanonicalConstraintConflict.TIME_NORMALIZATION_VERSION_MISMATCH);
        assertThat(result.time().interval()).isEmpty();
    }

    @Test
    void marksCanonicalConstraintsInconsistentOnRequiredIdentityAndTimeConflict() {
        var result = aggregator.aggregate(
                EventType.ACQUISITION,
                Set.of(
                        facts(
                                "2026-10-24T00:00:00Z",
                                "2026-10-25T00:00:00Z",
                                Map.of(BUYER, Set.of(BUYER_ID), TARGET, Set.of(TARGET_ID))),
                        facts(
                                "2026-11-01T00:00:00Z",
                                "2026-11-02T00:00:00Z",
                                Map.of(BUYER, Set.of(new UUID(0, 99)), TARGET, Set.of(TARGET_ID)))),
                2);

        assertThat(result.consistencyStatus()).isEqualTo(EventConsistencyStatus.INCONSISTENT);
        assertThat(result.conflicts())
                .containsExactlyInAnyOrder(DISJOINT_TIME_INTERVALS, REQUIRED_PARTICIPANT_CONFLICT);
        assertThat(result.time().interval()).isEmpty();
    }

    @Test
    void mergerConstraintsRequireTwoCommonOrganizations() {
        var firstOrganization = new UUID(0, 10);
        var secondOrganization = new UUID(0, 11);
        var differentOrganization = new UUID(0, 12);

        var result = aggregator.aggregate(
                EventType.MERGER,
                Set.of(
                        facts(
                                EventType.MERGER,
                                "2026-10-24T00:00:00Z",
                                "2026-10-25T00:00:00Z",
                                Map.of(ORGANIZATION, Set.of(firstOrganization, secondOrganization))),
                        facts(
                                EventType.MERGER,
                                "2026-10-24T00:00:00Z",
                                "2026-10-25T00:00:00Z",
                                Map.of(ORGANIZATION, Set.of(firstOrganization, differentOrganization)))),
                2);

        assertThat(result.consistencyStatus()).isEqualTo(EventConsistencyStatus.INCONSISTENT);
        assertThat(result.conflicts()).containsExactly(REQUIRED_PARTICIPANT_CONFLICT);
    }

    @Test
    void restatedCauseWithTheEffectDateAndOnlyProvisionalDriftKeepsTheEventConsistent() {
        var originalTarget = new UUID(0, 41);
        var restatedTarget = new UUID(0, 42);
        var original = new MentionResolutionFacts(
                EventType.ACQUISITION,
                dayTime("2026-10-22T00:00:00Z", "2026-10-23T00:00:00Z"),
                new ConfirmedIdentityFacts(
                        "entity-resolution-v1",
                        Map.of(BUYER, Set.of(BUYER_ID), TARGET, Set.of(originalTarget)),
                        Set.of(),
                        Set.of(originalTarget)),
                EventLifecycleStatus.OCCURRED);
        var restatedIdentities = new ConfirmedIdentityFacts(
                "entity-resolution-v1",
                Map.of(BUYER, Set.of(BUYER_ID), TARGET, Set.of(restatedTarget)),
                Set.of(),
                Set.of(restatedTarget));
        var restatedTime = dayTime("2026-10-23T00:00:00Z", "2026-10-24T00:00:00Z");
        var restated = new MentionResolutionFacts(
                EventType.ACQUISITION, restatedTime, restatedIdentities, EventLifecycleStatus.OCCURRED, true);

        var result = aggregator.aggregate(EventType.ACQUISITION, List.of(original, restated), 2);

        assertThat(result.consistencyStatus()).isEqualTo(EventConsistencyStatus.CONSISTENT);
        assertThat(result.time().interval())
                .contains(new CanonicalTimeInterval(
                        Instant.parse("2026-10-22T00:00:00Z"), Instant.parse("2026-10-23T00:00:00Z")));
        var plain = new MentionResolutionFacts(
                EventType.ACQUISITION, restatedTime, restatedIdentities, EventLifecycleStatus.OCCURRED);
        assertThat(aggregator
                        .aggregate(EventType.ACQUISITION, List.of(original, plain), 2)
                        .conflicts())
                .contains(DISJOINT_TIME_INTERVALS, REQUIRED_PARTICIPANT_CONFLICT);
    }

    /** REL-65: a restatement naming a catalog relative (Brent for crude oil) keeps the event consistent. */
    @Test
    void restatedCauseWithAConfirmedRelativeKeepsTheEventConsistent() {
        var crude = new UUID(0, 51);
        var brent = new UUID(0, 52);
        var original = new MentionResolutionFacts(
                EventType.ACQUISITION,
                dayTime("2026-11-02T00:00:00Z", "2026-11-03T00:00:00Z"),
                new ConfirmedIdentityFacts(
                        "entity-resolution-v1", Map.of(BUYER, Set.of(BUYER_ID), TARGET, Set.of(crude)), Set.of()),
                EventLifecycleStatus.OCCURRED);
        var restated = new MentionResolutionFacts(
                EventType.ACQUISITION,
                dayTime("2026-11-03T00:00:00Z", "2026-11-04T00:00:00Z"),
                new ConfirmedIdentityFacts(
                        "entity-resolution-v1", Map.of(BUYER, Set.of(BUYER_ID), TARGET, Set.of(brent)), Set.of()),
                EventLifecycleStatus.OCCURRED,
                true);

        assertThat(aggregator
                        .aggregate(EventType.ACQUISITION, List.of(original, restated), 2)
                        .consistencyStatus())
                .isEqualTo(EventConsistencyStatus.CONSISTENT);
    }

    @Test
    void restatementsAloneKeepTheirOwnDatesSoConflictingOnesStayApart() {
        var identities = new ConfirmedIdentityFacts(
                "entity-resolution-v1", Map.of(BUYER, Set.of(BUYER_ID), TARGET, Set.of(TARGET_ID)), Set.of());
        var early = new MentionResolutionFacts(
                EventType.ACQUISITION,
                dayTime("2026-10-23T00:00:00Z", "2026-10-24T00:00:00Z"),
                identities,
                EventLifecycleStatus.OCCURRED,
                true);
        var late = new MentionResolutionFacts(
                EventType.ACQUISITION,
                dayTime("2026-10-28T00:00:00Z", "2026-10-29T00:00:00Z"),
                identities,
                EventLifecycleStatus.OCCURRED,
                true);

        assertThat(aggregator
                        .aggregate(EventType.ACQUISITION, List.of(early, late), 2)
                        .conflicts())
                .contains(DISJOINT_TIME_INTERVALS);
        assertThat(aggregator
                        .aggregate(EventType.ACQUISITION, List.of(late), 1)
                        .time()
                        .interval())
                .as("a lone restatement keeps its own date")
                .contains(new CanonicalTimeInterval(
                        Instant.parse("2026-10-28T00:00:00Z"), Instant.parse("2026-10-29T00:00:00Z")));
    }

    private static NormalizedEventTime dayTime(String start, String end) {
        return new NormalizedEventTime(
                EventTimeKind.INTERVAL,
                TimeGranularity.DAY,
                Optional.of(new CanonicalTimeInterval(Instant.parse(start), Instant.parse(end))),
                "event-time-normalization-v1");
    }

    private static MentionResolutionFacts facts(
            String start, String end, Map<EventArgumentRole, Set<UUID>> participants) {
        return facts(EventType.ACQUISITION, start, end, participants);
    }

    private static MentionResolutionFacts facts(
            EventType eventType, String start, String end, Map<EventArgumentRole, Set<UUID>> participants) {
        return facts(eventType, start, end, participants, "event-time-normalization-v1");
    }

    private static MentionResolutionFacts facts(String start, String end, String timeVersion) {
        return facts(
                EventType.ACQUISITION,
                start,
                end,
                Map.of(BUYER, Set.of(BUYER_ID), TARGET, Set.of(TARGET_ID)),
                timeVersion);
    }

    private static MentionResolutionFacts facts(
            EventType eventType,
            String start,
            String end,
            Map<EventArgumentRole, Set<UUID>> participants,
            String timeVersion) {
        return new MentionResolutionFacts(
                eventType,
                new NormalizedEventTime(
                        EventTimeKind.INTERVAL,
                        TimeGranularity.DAY,
                        Optional.of(new CanonicalTimeInterval(Instant.parse(start), Instant.parse(end))),
                        timeVersion),
                new ConfirmedIdentityFacts("entity-resolution-v1", participants, Set.of()),
                EventLifecycleStatus.OCCURRED);
    }
}
