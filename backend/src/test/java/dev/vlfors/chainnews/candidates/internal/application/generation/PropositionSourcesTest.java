package dev.vlfors.chainnews.candidates.internal.application.generation;

import dev.vlfors.chainnews.candidates.internal.application.port.CandidatePropositionLinkStore.PropositionSource;
import dev.vlfors.chainnews.candidates.internal.application.ranking.CandidateRankingPolicy;
import dev.vlfors.chainnews.candidates.internal.domain.CandidateEventFacts;
import dev.vlfors.chainnews.candidates.internal.domain.CandidateEventType;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class PropositionSourcesTest {
    @Test
    void aPositivePropositionWithoutACueReachesTheQuotaAndADenialDoesNot() {
        var target = facts();
        var source = facts();
        var ranking = mock(CandidateRankingPolicy.class);
        when(ranking.probableDuplicate(any(), any())).thenReturn(false);
        when(ranking.evaluate(any(), any()))
                .thenReturn(new CandidateRankingPolicy.Evaluation(false, "MISSING_TIME", null));
        var positive = new PropositionSource(source.eventId(), "a".repeat(64), 1);

        var selected =
                PropositionSources.select(target, List.of(positive), Set.of(), 1, id -> Optional.of(source), ranking);

        assertThat(selected.only()).hasSize(1);
        assertThat(selected.only().getFirst().signals().reasonCodes()).contains(PropositionSources.REASON);
        assertThat(selected.only().getFirst().signals().reasonCodes())
                .doesNotContain("EXPLICIT", "IMPLIED", "IMPLIED_CLAIM");
    }

    @Test
    void oneQuotaStopsTheNextPositiveProposition() {
        var target = facts();
        var first = facts();
        var second = facts();
        var ranking = mock(CandidateRankingPolicy.class);
        when(ranking.probableDuplicate(any(), any())).thenReturn(false);
        when(ranking.evaluate(any(), any()))
                .thenReturn(new CandidateRankingPolicy.Evaluation(false, "MISSING_TIME", null));

        var selected = PropositionSources.select(
                target,
                List.of(
                        new PropositionSource(first.eventId(), "a".repeat(64), 1),
                        new PropositionSource(second.eventId(), "b".repeat(64), 1)),
                Set.of(),
                1,
                id -> Optional.of(id.equals(first.eventId()) ? first : second),
                ranking);

        assertThat(selected.only()).extracting(pair -> pair.source().eventId()).containsExactly(first.eventId());
        assertThat(selected.ineligible()).containsEntry("PROPOSITION_LIMIT", 1L);
    }

    @Test
    void propositionCanNominateAnOpenTypePairWithoutASearchAnchor() {
        var source = openFacts("NET_OUTFLOW");
        var target = openFacts("PRICE_DECLINE");
        var ranking = mock(CandidateRankingPolicy.class);
        when(ranking.probableDuplicate(any(), any())).thenReturn(false);
        when(ranking.evaluate(any(), any()))
                .thenReturn(new CandidateRankingPolicy.Evaluation(false, "NO_SHARED_ENTITY", null));

        var selected = PropositionSources.select(
                target,
                List.of(new PropositionSource(source.eventId(), "c".repeat(64), 1)),
                Set.of(),
                1,
                id -> Optional.of(source),
                ranking);

        assertThat(selected.only()).singleElement().satisfies(pair -> {
            assertThat(pair.source().unresolvedClassification()).isTrue();
            assertThat(pair.signals().reasonCodes()).contains("PROPOSITION", "NO_SHARED_ENTITY");
        });
    }

    private static CandidateEventFacts facts() {
        return new CandidateEventFacts(
                UUID.randomUUID(),
                1,
                1,
                1,
                CandidateEventType.MARKET_MOVEMENT,
                Instant.parse("2026-10-01T00:00:00Z"),
                Instant.parse("2026-10-02T00:00:00Z"),
                CandidateEventFacts.TimeGranularity.DAY,
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                CandidateEventFacts.ConsistencyStatus.CONSISTENT,
                CandidateEventFacts.IdentityStatus.CONFIRMED,
                List.of());
    }

    private static CandidateEventFacts openFacts(String rawType) {
        return new CandidateEventFacts(
                UUID.randomUUID(),
                1,
                1,
                1,
                null,
                Instant.parse("2026-10-01T00:00:00Z"),
                Instant.parse("2026-10-02T00:00:00Z"),
                CandidateEventFacts.TimeGranularity.DAY,
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                CandidateEventFacts.ConsistencyStatus.CONSISTENT,
                CandidateEventFacts.IdentityStatus.PROVISIONAL,
                List.of(),
                CandidateEventFacts.TimeBasis.STATED,
                null,
                rawType,
                "UNCLASSIFIED",
                1);
    }
}
