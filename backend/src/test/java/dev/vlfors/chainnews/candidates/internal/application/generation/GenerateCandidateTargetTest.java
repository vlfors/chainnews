package dev.vlfors.chainnews.candidates.internal.application.generation;

import dev.vlfors.chainnews.candidates.internal.application.port.CandidateClaimLinkStore;
import dev.vlfors.chainnews.candidates.internal.application.port.CandidateEventFactsStore;
import dev.vlfors.chainnews.candidates.internal.application.port.CandidateGenerationStore;
import dev.vlfors.chainnews.candidates.internal.application.port.CandidatePendingPropositionStore;
import dev.vlfors.chainnews.candidates.internal.application.port.CandidatePoolReader;
import dev.vlfors.chainnews.candidates.internal.application.port.CandidatePropositionLinkStore;
import dev.vlfors.chainnews.candidates.internal.application.port.CandidateSearchSettings;
import dev.vlfors.chainnews.candidates.internal.application.port.CandidateSearchTelemetry;
import dev.vlfors.chainnews.candidates.internal.application.port.ImpactSignatureStore;
import dev.vlfors.chainnews.candidates.internal.application.ranking.BoundedCandidatePool;
import dev.vlfors.chainnews.candidates.internal.application.ranking.CandidateRankingPolicy;
import dev.vlfors.chainnews.candidates.internal.application.ranking.CandidateTypePolicy;
import dev.vlfors.chainnews.candidates.internal.application.ranking.CommonEntityPolicy;
import dev.vlfors.chainnews.candidates.internal.domain.CandidateEntityRole;
import dev.vlfors.chainnews.candidates.internal.domain.CandidateEventFacts;
import dev.vlfors.chainnews.candidates.internal.domain.CandidateEventType;
import dev.vlfors.chainnews.candidates.internal.domain.CausalSignature;
import dev.vlfors.chainnews.candidates.internal.domain.DiscoveryChannel;
import dev.vlfors.chainnews.candidates.internal.domain.Fingerprint;
import org.assertj.core.groups.Tuple;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.times;

class GenerateCandidateTargetTest {
    private static final UUID ENTITY = new UUID(0, 501);

    @Test
    void eligiblePairTruncatedByTheBoundedPoolIsRankDisplaced() {
        var target = event(10, CandidateEventType.INFRASTRUCTURE_FAILURE, "2026-02-10T00:00:00Z", List.of(ENTITY));
        var near = event(11, CandidateEventType.NATURAL_DISASTER, "2026-02-08T00:00:00Z", List.of(ENTITY));
        var truncated = event(12, CandidateEventType.NATURAL_DISASTER, "2026-02-01T00:00:00Z", List.of(ENTITY));
        var ineligible = event(13, CandidateEventType.NATURAL_DISASTER, "2026-02-02T00:00:00Z", List.of());
        var factsStore = mock(CandidateEventFactsStore.class);
        when(factsStore.find(target.eventId())).thenReturn(Optional.of(target));
        when(factsStore.find(truncated.eventId())).thenReturn(Optional.of(truncated));
        when(factsStore.find(ineligible.eventId())).thenReturn(Optional.of(ineligible));
        var generationStore = mock(CandidateGenerationStore.class);
        var fingerprint = Fingerprint.sha256("previous");
        when(generationStore.lockTarget(target.eventId())).thenReturn(2L);
        when(generationStore.active(target.eventId()))
                .thenReturn(Optional.of(new CandidateGenerationStore.ActiveGeneration(
                        UUID.randomUUID(),
                        fingerprint,
                        fingerprint,
                        fingerprint,
                        "candidate-search-v1",
                        Map.of(truncated.eventId(), fingerprint, ineligible.eventId(), fingerprint))));
        var ranking = new CandidateRankingPolicy(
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
        var pool = new BoundedCandidatePool(
                (ignored, anchor, group, limit) -> List.of(near, truncated),
                ranking,
                new CommonEntityPolicy(),
                32,
                100,
                1);
        var settings = mock(CandidateSearchSettings.class);
        when(settings.configGeneration()).thenReturn(1L);
        when(settings.configFingerprint()).thenReturn(fingerprint);
        when(settings.searchVersion()).thenReturn("candidate-search-v1");
        when(settings.topK()).thenReturn(20);
        when(settings.auditTopM()).thenReturn(100);
        var generator = new GenerateCandidateTarget(
                factsStore,
                generationStore,
                pool,
                ranking,
                settings,
                mock(CandidateSearchTelemetry.class),
                mock(CandidateClaimLinkStore.class));

        generator.execute(target.eventId(), 2);

        var replacement = ArgumentCaptor.forClass(CandidateGenerationStore.Replacement.class);
        verify(generationStore).replace(replacement.capture());
        assertThat(replacement.getValue().removalReasons())
                .containsExactlyInAnyOrderEntriesOf(Map.of(
                        truncated.eventId(), CandidateRemovalReason.RANK_DISPLACED,
                        ineligible.eventId(), CandidateRemovalReason.NO_LONGER_ELIGIBLE));
    }

    @Test
    void openTypeSearchUsesTheOrdinaryTopKWithoutAClassificationQuota() {
        var target = event(60, CandidateEventType.INFRASTRUCTURE_FAILURE, "2026-02-10T00:00:00Z", List.of(ENTITY));
        var known = event(61, CandidateEventType.NATURAL_DISASTER, "2026-02-08T00:00:00Z", List.of(ENTITY));
        var first = unknownEvent(62, "NET_OUTFLOW", "2026-02-07T00:00:00Z", ENTITY);
        var second = unknownEvent(63, "TARGET_PRICE_CUT", "2026-02-06T00:00:00Z", ENTITY);
        var overflow = unknownEvent(64, "REGULATORY_APPROVAL", "2026-02-05T00:00:00Z", ENTITY);
        var factsStore = mock(CandidateEventFactsStore.class);
        when(factsStore.find(target.eventId())).thenReturn(Optional.of(target));
        var generationStore = mock(CandidateGenerationStore.class);
        when(generationStore.lockTarget(target.eventId())).thenReturn(1L);
        when(generationStore.active(target.eventId())).thenReturn(Optional.empty());
        var ranking = new CandidateRankingPolicy(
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
        var pool = new BoundedCandidatePool(
                (ignored, anchor, group, limit) -> List.of(known, first, second, overflow),
                ranking,
                new CommonEntityPolicy(),
                32,
                100,
                20);
        var settings = mock(CandidateSearchSettings.class);
        when(settings.configGeneration()).thenReturn(1L);
        when(settings.configFingerprint()).thenReturn(Fingerprint.sha256("open-type-quota"));
        when(settings.searchVersion()).thenReturn("candidate-search-v2");
        when(settings.topK()).thenReturn(20);
        when(settings.auditTopM()).thenReturn(100);

        new GenerateCandidateTarget(
                        factsStore,
                        generationStore,
                        pool,
                        ranking,
                        settings,
                        mock(CandidateSearchTelemetry.class),
                        mock(CandidateClaimLinkStore.class))
                .execute(target.eventId(), 1);

        var replacement = ArgumentCaptor.forClass(CandidateGenerationStore.Replacement.class);
        verify(generationStore).replace(replacement.capture());
        var value = replacement.getValue();
        var selected = value.ranked().subList(0, value.selectedCount());
        assertThat(selected).hasSize(4);
        assertThat(selected)
                .filteredOn(pair -> pair.source().unresolvedClassification())
                .hasSize(3);
        assertThat(value.ranked().subList(value.selectedCount(), value.ranked().size()))
                .isEmpty();
    }

    @Test
    void openEndpointOwnershipExcludesItsPairWhileIndependentImpactStillSelectsAnotherSource() {
        var target = event(30, CandidateEventType.MARKET_MOVEMENT, "2026-03-02T00:00:00Z", List.of());
        var source = event(31, CandidateEventType.PRODUCTION_CHANGE, "2026-03-01T00:00:00Z", List.of());
        var ownedSource = event(32, CandidateEventType.PRODUCTION_CHANGE, "2026-03-01T00:00:00Z", List.of());
        var factsStore = mock(CandidateEventFactsStore.class);
        when(factsStore.find(target.eventId())).thenReturn(Optional.of(target));
        when(factsStore.find(source.eventId())).thenReturn(Optional.of(source));
        when(factsStore.find(ownedSource.eventId())).thenReturn(Optional.of(ownedSource));
        var generationStore = mock(CandidateGenerationStore.class);
        when(generationStore.lockTarget(target.eventId())).thenReturn(1L);
        when(generationStore.active(target.eventId())).thenReturn(Optional.empty());
        var ranking = new CandidateRankingPolicy(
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
        var pool = new BoundedCandidatePool(
                (ignored, anchor, group, limit) -> List.of(), ranking, new CommonEntityPolicy(), 32, 100, 1);
        var settings = mock(CandidateSearchSettings.class);
        when(settings.configGeneration()).thenReturn(1L);
        when(settings.configFingerprint()).thenReturn(Fingerprint.sha256("config"));
        when(settings.searchVersion()).thenReturn("candidate-search-v1");
        when(settings.topK()).thenReturn(20);
        when(settings.auditTopM()).thenReturn(100);
        when(settings.propositionV2Enabled()).thenReturn(true);
        when(settings.impactExposureEnabled()).thenReturn(true);
        when(settings.impactExposureQuota()).thenReturn(5);
        when(settings.impactExposureTopN()).thenReturn(10);
        when(settings.auditSnapshot()).thenReturn(Map.of());
        var pending = mock(CandidatePendingPropositionStore.class);
        when(pending.openOwnedCausesOf(target.eventId())).thenReturn(List.of(ownedSource.eventId()));
        var impact = mock(ImpactSignatureStore.class);
        var exposure = signature(target.eventId(), CausalSignature.Role.EXPOSURE);
        var impactSignature = signature(source.eventId(), CausalSignature.Role.IMPACT);
        when(impact.exposure(target.eventId())).thenReturn(Optional.of(exposure));
        when(impact.overlapping(exposure, 10))
                .thenReturn(List.of(impactSignature, signature(ownedSource.eventId(), CausalSignature.Role.IMPACT)));

        new GenerateCandidateTarget(
                        factsStore,
                        generationStore,
                        pool,
                        ranking,
                        settings,
                        mock(CandidateSearchTelemetry.class),
                        mock(CandidateClaimLinkStore.class),
                        null,
                        null,
                        impact,
                        pending)
                .execute(target.eventId(), 1);

        var replacement = ArgumentCaptor.forClass(CandidateGenerationStore.Replacement.class);
        verify(generationStore).replace(replacement.capture());
        var selected = replacement.getValue().ranked().stream()
                .limit(replacement.getValue().selectedCount())
                .toList();
        assertThat(selected).singleElement().satisfies(pair -> {
            assertThat(pair.source().eventId()).isEqualTo(source.eventId());
            assertThat(pair.origin()).isEqualTo("IMPACT_EXPOSURE");
            assertThat(pair.rank()).isEqualTo(1);
            assertThat(pair.signals().reasonCodes()).containsExactly("IMPACT_EXPOSURE");
            assertThat(pair.channels()).extracting(DiscoveryChannel::channel).containsExactly("IMPACT_EXPOSURE");
            assertThat(pair.channels()).allSatisfy(channel -> {
                assertThat(channel.quotaDecision()).isEqualTo("SELECTED");
                assertThat(channel.rank()).isBetween(1, 2);
            });
            assertThat(pair.channels()).extracting(DiscoveryChannel::rank).containsExactly(1);
        });
        assertThat(replacement.getValue().selectedCount()).isEqualTo(1);
        assertThat(replacement.getValue().ranked()).hasSize(1);
        assertThat(replacement.getValue().funnel())
                .containsEntry("selected.pendingProposition", 0L)
                .containsEntry("excluded.openEndpointOwned", 1L);
        verify(pending).openOwnedCausesOf(target.eventId());
    }

    @Test
    void unusedAnchorCapacitySpillsOverToRankedImpactSources() {
        var target = event(70, CandidateEventType.MARKET_MOVEMENT, "2026-03-04T00:00:00Z", List.of());
        var first = event(71, CandidateEventType.PRODUCTION_CHANGE, "2026-03-01T00:00:00Z", List.of());
        var second = event(72, CandidateEventType.PRODUCTION_CHANGE, "2026-03-02T00:00:00Z", List.of());
        var third = event(73, CandidateEventType.PRODUCTION_CHANGE, "2026-03-03T00:00:00Z", List.of());
        var factsStore = mock(CandidateEventFactsStore.class);
        when(factsStore.find(target.eventId())).thenReturn(Optional.of(target));
        for (var source : List.of(first, second, third)) {
            when(factsStore.find(source.eventId())).thenReturn(Optional.of(source));
        }
        var generationStore = mock(CandidateGenerationStore.class);
        when(generationStore.lockTarget(target.eventId())).thenReturn(1L);
        when(generationStore.active(target.eventId())).thenReturn(Optional.empty());
        var ranking = new CandidateRankingPolicy(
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
        var pool = new BoundedCandidatePool(
                (ignored, anchor, group, limit) -> List.of(), ranking, new CommonEntityPolicy(), 32, 100, 2);
        var settings = mock(CandidateSearchSettings.class);
        when(settings.configGeneration()).thenReturn(1L);
        when(settings.configFingerprint()).thenReturn(Fingerprint.sha256("spillover-config"));
        when(settings.searchVersion()).thenReturn("candidate-search-v3-open-endpoints");
        when(settings.topK()).thenReturn(2);
        when(settings.auditTopM()).thenReturn(100);
        when(settings.impactExposureEnabled()).thenReturn(true);
        when(settings.impactExposureQuota()).thenReturn(1);
        when(settings.impactExposureTopN()).thenReturn(10);
        when(settings.auditSnapshot()).thenReturn(Map.of());
        var impact = mock(ImpactSignatureStore.class);
        var exposure = signature(target.eventId(), CausalSignature.Role.EXPOSURE);
        when(impact.exposure(target.eventId())).thenReturn(Optional.of(exposure));
        when(impact.overlapping(exposure, 10))
                .thenReturn(List.of(first, second, third).stream()
                        .map(source -> signature(source.eventId(), CausalSignature.Role.IMPACT))
                        .toList());

        new GenerateCandidateTarget(
                        factsStore,
                        generationStore,
                        pool,
                        ranking,
                        settings,
                        mock(CandidateSearchTelemetry.class),
                        mock(CandidateClaimLinkStore.class),
                        null,
                        null,
                        impact)
                .execute(target.eventId(), 1);

        var replacement = ArgumentCaptor.forClass(CandidateGenerationStore.Replacement.class);
        verify(generationStore).replace(replacement.capture());
        assertThat(replacement.getValue().selectedCount()).isEqualTo(2);
        assertThat(replacement.getValue().ranked().stream().limit(2).toList())
                .allSatisfy(pair -> assertThat(pair.channels())
                        .allSatisfy(
                                channel -> assertThat(channel.quotaDecision()).isEqualTo("SELECTED")));
        assertThat(replacement.getValue().ineligibleCounts()).containsEntry("IMPACT_EXPOSURE_LIMIT", 1L);
    }

    @Test
    void aQuotaRejectedChannelIsAuditedWhenAnotherChannelAdmitsThePair() {
        var target = event(40, CandidateEventType.MARKET_MOVEMENT, "2026-03-02T00:00:00Z", List.of());
        var source = event(41, CandidateEventType.PRODUCTION_CHANGE, "2026-03-01T00:00:00Z", List.of());
        var factsStore = mock(CandidateEventFactsStore.class);
        when(factsStore.find(target.eventId())).thenReturn(Optional.of(target));
        when(factsStore.find(source.eventId())).thenReturn(Optional.of(source));
        var generationStore = mock(CandidateGenerationStore.class);
        when(generationStore.lockTarget(target.eventId())).thenReturn(1L);
        when(generationStore.active(target.eventId())).thenReturn(Optional.empty());
        var ranking = new CandidateRankingPolicy(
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
        var pool = new BoundedCandidatePool(
                (ignored, anchor, group, limit) -> List.of(), ranking, new CommonEntityPolicy(), 32, 100, 1);
        var settings = mock(CandidateSearchSettings.class);
        when(settings.configGeneration()).thenReturn(1L);
        when(settings.configFingerprint()).thenReturn(Fingerprint.sha256("quota-config"));
        when(settings.searchVersion()).thenReturn("candidate-search-v1");
        // No unused anchor capacity: this test exercises retained audit state, not spillover.
        when(settings.topK()).thenReturn(0);
        when(settings.auditTopM()).thenReturn(100);
        when(settings.propositionV2Enabled()).thenReturn(true);
        when(settings.propositionSourceQuota()).thenReturn(0);
        when(settings.impactExposureEnabled()).thenReturn(true, false, true);
        when(settings.impactExposureQuota()).thenReturn(5);
        when(settings.impactExposureTopN()).thenReturn(10);
        when(settings.auditSnapshot()).thenReturn(Map.of());
        var propositions = mock(CandidatePropositionLinkStore.class);
        when(propositions.positiveCauses(target.eventId()))
                .thenReturn(List.of(
                        new CandidatePropositionLinkStore.PropositionSource(source.eventId(), "proposition-link", 1)));
        var impact = mock(ImpactSignatureStore.class);
        var exposure = signature(target.eventId(), CausalSignature.Role.EXPOSURE);
        when(impact.exposure(target.eventId())).thenReturn(Optional.of(exposure));
        when(impact.overlapping(exposure, 10))
                .thenReturn(List.of(signature(source.eventId(), CausalSignature.Role.IMPACT)));

        var generator = new GenerateCandidateTarget(
                factsStore,
                generationStore,
                pool,
                ranking,
                settings,
                mock(CandidateSearchTelemetry.class),
                mock(CandidateClaimLinkStore.class),
                propositions,
                null,
                impact);
        generator.execute(target.eventId(), 1);
        generator.execute(target.eventId(), 1);
        generator.execute(target.eventId(), 1);

        var replacement = ArgumentCaptor.forClass(CandidateGenerationStore.Replacement.class);
        verify(generationStore, times(3)).replace(replacement.capture());
        var enabled = replacement.getAllValues().get(0);
        var disabled = replacement.getAllValues().get(1);
        var reenabled = replacement.getAllValues().get(2);
        assertThat(enabled.ranked().stream().limit(enabled.selectedCount()).toList())
                .singleElement()
                .satisfies(pair -> {
                    assertThat(pair.channels())
                            .extracting(DiscoveryChannel::channel, DiscoveryChannel::quotaDecision)
                            .containsExactlyInAnyOrder(
                                    Tuple.tuple("PROPOSITION", "RETAINED_NOT_SELECTED"),
                                    Tuple.tuple("IMPACT_EXPOSURE", "SELECTED"));
                });
        assertThat(disabled.selectedCount()).isZero();
        assertThat(disabled.ranked())
                .singleElement()
                .satisfies(pair -> assertThat(pair.channels()).singleElement().satisfies(channel -> {
                    assertThat(channel.channel()).isEqualTo("PROPOSITION");
                    assertThat(channel.quotaDecision()).isEqualTo("RETAINED_NOT_SELECTED");
                }));
        assertThat(reenabled.ranked().stream().limit(reenabled.selectedCount()).toList())
                .singleElement()
                .satisfies(pair -> assertThat(pair.channels()).hasSize(2));
    }

    @Test
    void pairFoundOnlyThroughAProvisionalEntityIsCountedAsProvisionalAnchorSelection() {
        var acme = new CandidateEventFacts.EntityFact(new UUID(7, 1), "acme-robotics", 1, "COMPANY", true);
        var target = facts(20, CandidateEventType.FINANCIAL_RESULTS, "2026-02-10T00:00:00Z", acme);
        var source = facts(21, CandidateEventType.LEADERSHIP_CHANGE, "2026-02-08T00:00:00Z", acme);
        var factsStore = mock(CandidateEventFactsStore.class);
        when(factsStore.find(target.eventId())).thenReturn(Optional.of(target));
        var generationStore = mock(CandidateGenerationStore.class);
        when(generationStore.lockTarget(target.eventId())).thenReturn(1L);
        when(generationStore.active(target.eventId())).thenReturn(Optional.empty());
        var ranking = new CandidateRankingPolicy(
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
        var reader = new CandidatePoolReader() {
            @Override
            public List<CandidateEventFacts> findSources(CandidateEventFacts t, UUID anchor, String group, int limit) {
                return List.of();
            }

            @Override
            public List<CandidateEventFacts> findSourcesByProvisionalAnchor(
                    CandidateEventFacts t, UUID anchor, int limit) {
                return List.of(source);
            }
        };
        var pool = new BoundedCandidatePool(reader, ranking, new CommonEntityPolicy(), 32, 100, 10, 0, 3);
        var fingerprint = Fingerprint.sha256("config");
        var settings = mock(CandidateSearchSettings.class);
        when(settings.configGeneration()).thenReturn(1L);
        when(settings.configFingerprint()).thenReturn(fingerprint);
        when(settings.searchVersion()).thenReturn("candidate-search-v1");
        when(settings.topK()).thenReturn(20);
        when(settings.auditTopM()).thenReturn(100);
        var telemetry = mock(CandidateSearchTelemetry.class);

        new GenerateCandidateTarget(
                        factsStore,
                        generationStore,
                        pool,
                        ranking,
                        settings,
                        telemetry,
                        mock(CandidateClaimLinkStore.class))
                .execute(target.eventId(), 1);

        verify(telemetry).pairsEvaluated("SELECTED", CandidateRankingPolicy.PROVISIONAL_ANCHOR, 1L);
    }

    private static CausalSignature signature(UUID eventId, CausalSignature.Role role) {
        return new CausalSignature(
                eventId,
                role,
                CausalSignature.GENERATOR_VERSION,
                List.of("supply"),
                "down",
                List.of("price"),
                "days",
                "evidence-" + role.name());
    }

    private static CandidateEventFacts facts(
            long id, CandidateEventType type, String start, CandidateEventFacts.EntityFact entity) {
        var begin = Instant.parse(start);
        return new CandidateEventFacts(
                new UUID(0, id),
                1,
                1,
                1,
                type,
                begin,
                begin.plus(Duration.ofDays(1)),
                CandidateEventFacts.TimeGranularity.DAY,
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                CandidateEventFacts.ConsistencyStatus.CONSISTENT,
                CandidateEventFacts.IdentityStatus.PROVISIONAL,
                List.of(entity));
    }

    private static CandidateEventFacts event(long id, CandidateEventType type, String start, List<UUID> entities) {
        var begin = Instant.parse(start);
        return new CandidateEventFacts(
                new UUID(0, id),
                1,
                1,
                1,
                type,
                begin,
                begin.plus(Duration.ofDays(1)),
                CandidateEventFacts.TimeGranularity.DAY,
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                CandidateEventFacts.ConsistencyStatus.CONSISTENT,
                CandidateEventFacts.IdentityStatus.CONFIRMED,
                entities.stream()
                        .map(entity -> new CandidateEventFacts.EntityFact(
                                entity, "a".repeat(64), 1, CandidateEntityRole.LOCATION, false))
                        .toList());
    }

    private static CandidateEventFacts unknownEvent(long id, String rawType, String start, UUID entity) {
        var begin = Instant.parse(start);
        return new CandidateEventFacts(
                new UUID(0, id),
                1,
                1,
                1,
                null,
                begin,
                begin.plus(Duration.ofDays(1)),
                CandidateEventFacts.TimeGranularity.DAY,
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                CandidateEventFacts.ConsistencyStatus.CONSISTENT,
                CandidateEventFacts.IdentityStatus.PROVISIONAL,
                List.of(new CandidateEventFacts.EntityFact(
                        entity, "a".repeat(64), 1, CandidateEntityRole.LOCATION, false)),
                CandidateEventFacts.TimeBasis.STATED,
                null,
                rawType,
                "UNCLASSIFIED",
                1);
    }
}
