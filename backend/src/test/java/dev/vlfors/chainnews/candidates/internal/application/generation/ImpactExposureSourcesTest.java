package dev.vlfors.chainnews.candidates.internal.application.generation;

import dev.vlfors.chainnews.candidates.internal.domain.CandidateEventFacts;
import dev.vlfors.chainnews.candidates.internal.domain.CandidateEventType;
import dev.vlfors.chainnews.candidates.internal.domain.CausalSignature;
import dev.vlfors.chainnews.events.candidatefacts.TemporalEvidence;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ImpactExposureSourcesTest {
    @Test
    void classOverlapAdmitsASourceThatSharesNoEntity() {
        var target = facts();
        var source = facts();
        var exposure = signature(target.eventId(), CausalSignature.Role.EXPOSURE, "shipping", "fuel");
        var impact = signature(source.eventId(), CausalSignature.Role.IMPACT, "shipping");

        var selected = ImpactExposureSources.select(
                target, exposure, List.of(new ImpactExposureSources.Candidate(source, impact)), Set.of(), 5);

        assertThat(selected.only()).singleElement().satisfies(pair -> {
            assertThat(pair.source().eventId()).isEqualTo(source.eventId());
            assertThat(pair.source().entities()).isEmpty();
            assertThat(pair.signals().reasonCodes()).contains(ImpactExposureSources.REASON);
        });
    }

    @Test
    void unrelatedClassesStayOutsideTheQuota() {
        var target = facts();
        var close = facts();
        var far = facts();
        var exposure = signature(target.eventId(), CausalSignature.Role.EXPOSURE, "shipping", "fuel");

        var selected = ImpactExposureSources.select(
                target,
                exposure,
                List.of(
                        new ImpactExposureSources.Candidate(
                                close, signature(close.eventId(), CausalSignature.Role.IMPACT, "shipping", "fuel")),
                        new ImpactExposureSources.Candidate(
                                far, signature(far.eventId(), CausalSignature.Role.IMPACT, "sport"))),
                Set.of(),
                1);

        assertThat(selected.only()).extracting(pair -> pair.source().eventId()).containsExactly(close.eventId());
        assertThat(selected.ineligible()).containsEntry("IMPACT_NO_CLASS_OVERLAP", 1L);
    }

    @Test
    void theQuotaStopsAWeakerOverlapFromCrowdingTheSelection() {
        var target = facts();
        var stronger = facts();
        var weaker = facts();
        var exposure = signature(target.eventId(), CausalSignature.Role.EXPOSURE, "shipping", "fuel", "ports");

        var selected = ImpactExposureSources.select(
                target,
                exposure,
                List.of(
                        new ImpactExposureSources.Candidate(
                                weaker, signature(weaker.eventId(), CausalSignature.Role.IMPACT, "ports")),
                        new ImpactExposureSources.Candidate(
                                stronger,
                                signature(stronger.eventId(), CausalSignature.Role.IMPACT, "shipping", "fuel"))),
                Set.of(),
                1);

        assertThat(selected.only()).extracting(pair -> pair.source().eventId()).containsExactly(stronger.eventId());
        assertThat(selected.ineligible()).containsEntry("IMPACT_EXPOSURE_LIMIT", 1L);
    }

    @Test
    void equalOverlapPrefersPastAndCloserSourcesButRejectsAnOccurredFutureSource() {
        var target = factsAt("2026-11-10T00:00:00Z");
        var future = factsAt("2026-11-11T00:00:00Z");
        var farPast = factsAt("2026-10-01T00:00:00Z");
        var closePast = factsAt("2026-11-09T00:00:00Z");
        var unknown = facts();
        var exposure = signature(target.eventId(), CausalSignature.Role.EXPOSURE, "capital-markets");

        var selected = ImpactExposureSources.select(
                target,
                exposure,
                List.of(candidate(future), candidate(farPast), candidate(unknown), candidate(closePast)),
                Set.of(),
                4);

        assertThat(selected.only())
                .extracting(pair -> pair.source().eventId())
                .containsExactly(closePast.eventId(), farPast.eventId(), unknown.eventId());
        assertThat(selected.ineligible()).containsEntry("IMPACT_TEMPORAL_ORDER_UNPROVEN", 1L);
    }

    @Test
    void anImpactOnlyPairRequiresNonOverlappingOccurredDays() {
        var sameDayTarget = factsAt("2026-11-03T00:00:00Z", 86_400);
        var sameDaySource = factsAt("2026-11-03T00:00:00Z", 86_400);
        var nextDayTarget = factsAt("2026-11-04T00:00:00Z", 86_400);
        var exposure = signature(sameDayTarget.eventId(), CausalSignature.Role.EXPOSURE, "capital-markets");

        var rejected =
                ImpactExposureSources.select(sameDayTarget, exposure, List.of(candidate(sameDaySource)), Set.of(), 5);
        var selected = ImpactExposureSources.select(
                nextDayTarget,
                signature(nextDayTarget.eventId(), CausalSignature.Role.EXPOSURE, "capital-markets"),
                List.of(candidate(sameDaySource)),
                Set.of(),
                5);

        assertThat(rejected.only()).isEmpty();
        assertThat(rejected.ineligible()).containsEntry("IMPACT_TEMPORAL_ORDER_UNPROVEN", 1L);
        assertThat(selected.only())
                .singleElement()
                .extracting(pair -> pair.source().eventId())
                .isEqualTo(sameDaySource.eventId());
    }

    @Test
    void anUnknownTargetTimeDoesNotBecomeAFalseTemporalRejection() {
        var source = factsAt("2026-11-12T00:00:00Z", 86_400);
        var targetStart = Instant.parse("2026-11-16T00:00:00Z");
        var target = new CandidateEventFacts(
                UUID.randomUUID(),
                1,
                1,
                1,
                CandidateEventType.MARKET_MOVEMENT,
                targetStart,
                targetStart.plusSeconds(86_400),
                CandidateEventFacts.TimeGranularity.UNKNOWN,
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                CandidateEventFacts.ConsistencyStatus.CONSISTENT,
                CandidateEventFacts.IdentityStatus.CONFIRMED,
                List.of(),
                CandidateEventFacts.TimeBasis.STATED,
                TemporalEvidence.unknown("model-omitted-time"));

        var selected = ImpactExposureSources.select(
                target,
                signature(target.eventId(), CausalSignature.Role.EXPOSURE, "shipping"),
                List.of(new ImpactExposureSources.Candidate(
                        source, signature(source.eventId(), CausalSignature.Role.IMPACT, "shipping"))),
                Set.of(),
                5);

        assertThat(selected.only())
                .singleElement()
                .extracting(pair -> pair.source().eventId())
                .isEqualTo(source.eventId());
        assertThat(selected.ineligible()).doesNotContainKey("IMPACT_TEMPORAL_ORDER_UNPROVEN");
    }

    @Test
    void d01RejectsTheLaterMarketMoveAgainstTheEarlierAnnouncement() {
        var source = factsAt("2026-11-04T00:00:00Z", 86_400);
        var start = Instant.parse("2026-11-02T00:00:00Z");
        var announcement = new CandidateEventFacts(
                UUID.randomUUID(),
                1,
                1,
                1,
                CandidateEventType.PUBLIC_STATEMENT,
                start,
                start.plusSeconds(86_400),
                CandidateEventFacts.TimeGranularity.DAY,
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                CandidateEventFacts.ConsistencyStatus.CONSISTENT,
                CandidateEventFacts.IdentityStatus.PROVISIONAL,
                List.of(),
                CandidateEventFacts.TimeBasis.STATED,
                TemporalEvidence.statedInterval("test", start));

        var selected = ImpactExposureSources.select(
                announcement,
                signature(announcement.eventId(), CausalSignature.Role.EXPOSURE, "announcement"),
                List.of(new ImpactExposureSources.Candidate(
                        source, signature(source.eventId(), CausalSignature.Role.IMPACT, "announcement"))),
                Set.of(),
                5);

        assertThat(selected.only()).isEmpty();
        assertThat(selected.ineligible()).containsEntry("IMPACT_TEMPORAL_ORDER_UNPROVEN", 1L);
    }

    @Test
    void aPlannedUnknownContentEventIsNotMistakenForItsEarlierAnnouncement() {
        var source = factsAt("2026-11-04T00:00:00Z", 86_400);
        var planned = new CandidateEventFacts(
                UUID.randomUUID(),
                1,
                1,
                1,
                CandidateEventType.PRODUCTION_CHANGE,
                null,
                null,
                CandidateEventFacts.TimeGranularity.UNKNOWN,
                CandidateEventFacts.LifecycleStatus.PLANNED,
                CandidateEventFacts.ConsistencyStatus.CONSISTENT,
                CandidateEventFacts.IdentityStatus.PROVISIONAL,
                List.of(),
                CandidateEventFacts.TimeBasis.STATED,
                TemporalEvidence.unknown("planned-date-unknown"));

        var selected = ImpactExposureSources.select(
                planned,
                signature(planned.eventId(), CausalSignature.Role.EXPOSURE, "physical-supply"),
                List.of(new ImpactExposureSources.Candidate(
                        source, signature(source.eventId(), CausalSignature.Role.IMPACT, "physical-supply"))),
                Set.of(),
                5);

        assertThat(selected.only())
                .singleElement()
                .extracting(pair -> pair.source().eventId())
                .isEqualTo(source.eventId());
        assertThat(selected.ineligible()).doesNotContainKey("IMPACT_TEMPORAL_ORDER_UNPROVEN");
    }

    @Test
    void aSelfPairAndAnInconsistentSourceStayOutWhileMissingTimeDoesNot() {
        var target = facts();
        var inconsistent = new CandidateEventFacts(
                UUID.randomUUID(),
                1,
                1,
                1,
                CandidateEventType.MARKET_MOVEMENT,
                null,
                null,
                CandidateEventFacts.TimeGranularity.UNKNOWN,
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                CandidateEventFacts.ConsistencyStatus.INCONSISTENT,
                CandidateEventFacts.IdentityStatus.CONFIRMED,
                List.of());
        var exposure = signature(target.eventId(), CausalSignature.Role.EXPOSURE, "shipping");

        var selected = ImpactExposureSources.select(
                target,
                exposure,
                List.of(
                        new ImpactExposureSources.Candidate(
                                target, signature(target.eventId(), CausalSignature.Role.IMPACT, "shipping")),
                        new ImpactExposureSources.Candidate(
                                inconsistent,
                                signature(inconsistent.eventId(), CausalSignature.Role.IMPACT, "shipping")),
                        new ImpactExposureSources.Candidate(
                                facts(), signature(UUID.randomUUID(), CausalSignature.Role.IMPACT, "shipping"))),
                Set.of(),
                5);

        assertThat(selected.only()).hasSize(1);
        assertThat(selected.only().getFirst().source().timeStart()).isNull();
        assertThat(selected.ineligible()).containsKeys("IMPACT_SELF_PAIR", "IMPACT_INCONSISTENT_EVENT");
    }

    @Test
    void theSameFactsProduceTheSameSignatureAndAPaidCallNeedsBudget() {
        var facts = facts();
        var first = ImpactSignaturePlanner.plan(facts, CausalSignature.Role.IMPACT, List.of("Shipping", "shipping"));
        var second = ImpactSignaturePlanner.plan(facts, CausalSignature.Role.IMPACT, List.of("shipping"));

        assertThat(first.fingerprint()).isEqualTo(second.fingerprint());
        assertThat(first.classes()).containsExactly("shipping");
        ImpactSignatureBudget.admit(0, 0, 0);
        assertThatThrownBy(() -> ImpactSignatureBudget.admit(0.01, 0, 0)).isInstanceOf(IllegalStateException.class);
        assertThat(ImpactSignatureJobs.decide(first.evidenceFingerprint(), "DONE", first.evidenceFingerprint()))
                .isEqualTo(ImpactSignatureJobs.Decision.SKIP);
        assertThat(ImpactSignatureJobs.decide(first.evidenceFingerprint(), "DONE", "other"))
                .isEqualTo(ImpactSignatureJobs.Decision.RUN);
    }

    private static CandidateEventFacts facts() {
        return new CandidateEventFacts(
                UUID.randomUUID(),
                1,
                1,
                1,
                CandidateEventType.MARKET_MOVEMENT,
                null,
                null,
                CandidateEventFacts.TimeGranularity.UNKNOWN,
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                CandidateEventFacts.ConsistencyStatus.CONSISTENT,
                CandidateEventFacts.IdentityStatus.CONFIRMED,
                List.of());
    }

    private static CandidateEventFacts factsAt(String instant) {
        return factsAt(instant, 1);
    }

    private static CandidateEventFacts factsAt(String instant, long durationSeconds) {
        var start = Instant.parse(instant);
        return new CandidateEventFacts(
                UUID.randomUUID(),
                1,
                1,
                1,
                CandidateEventType.MARKET_MOVEMENT,
                start,
                start.plusSeconds(durationSeconds),
                CandidateEventFacts.TimeGranularity.INSTANT,
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                CandidateEventFacts.ConsistencyStatus.CONSISTENT,
                CandidateEventFacts.IdentityStatus.CONFIRMED,
                List.of(),
                CandidateEventFacts.TimeBasis.STATED,
                TemporalEvidence.statedInterval("test", start));
    }

    private static ImpactExposureSources.Candidate candidate(CandidateEventFacts facts) {
        return new ImpactExposureSources.Candidate(
                facts, signature(facts.eventId(), CausalSignature.Role.IMPACT, "capital-markets"));
    }

    private static CausalSignature signature(UUID eventId, CausalSignature.Role role, String... classes) {
        return new CausalSignature(
                eventId,
                role,
                CausalSignature.GENERATOR_VERSION,
                List.of(classes),
                "UNKNOWN",
                List.of(),
                "UNKNOWN",
                "a".repeat(64));
    }
}
