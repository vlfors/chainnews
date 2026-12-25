package dev.vlfors.chainnews.graph.internal.adapter.events;

import dev.vlfors.chainnews.events.causalcontext.CausalAnalysisContextReader;
import dev.vlfors.chainnews.events.causalcontext.EventContextRequest;
import dev.vlfors.chainnews.events.causalcontext.EventContextResult;
import dev.vlfors.chainnews.events.causalcontext.EventPairRequest;
import dev.vlfors.chainnews.events.causalcontext.RelationClaimEvidence;
import dev.vlfors.chainnews.events.causalcontext.RelationClaimEvidenceSet;
import dev.vlfors.chainnews.graph.internal.application.port.GraphProjectionStore.ClaimQuote;
import dev.vlfors.chainnews.graph.internal.application.port.HypothesisClaimQuotes.Pair;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class EventsHypothesisClaimQuotesTest {
    private static final UUID CAUSE = UUID.randomUUID();
    private static final UUID EFFECT = UUID.randomUUID();
    private static final UUID ARTICLE = UUID.randomUUID();

    @Test
    void keepsOnlyClaimsInTheHypothesisDirection() {
        var forward = claim(CAUSE, EFFECT, "Oil fell, pushing yields lower");
        var reverse = claim(EFFECT, CAUSE, "Yields fell, so oil dropped");
        var quotes = new EventsHypothesisClaimQuotes(reader(List.of(forward, reverse)));

        var result = quotes.find(List.of(new Pair(CAUSE, EFFECT)));

        assertThat(result).containsOnlyKeys(new Pair(CAUSE, EFFECT));
        assertThat(result.get(new Pair(CAUSE, EFFECT)))
                .containsExactly(new ClaimQuote(ARTICLE, "Oil fell, pushing yields lower"));
    }

    @Test
    void pairWithoutActiveClaimsHasNoQuote() {
        var quotes = new EventsHypothesisClaimQuotes(reader(List.of()));

        assertThat(quotes.find(List.of(new Pair(CAUSE, EFFECT)))).isEmpty();
        assertThat(quotes.find(List.of())).isEmpty();
    }

    private static CausalAnalysisContextReader reader(List<RelationClaimEvidence> claims) {
        return new CausalAnalysisContextReader() {
            @Override
            public List<EventContextResult> read(Collection<EventContextRequest> requests) {
                return List.of();
            }

            @Override
            public boolean historyReady() {
                return true;
            }

            @Override
            public List<RelationClaimEvidenceSet> findRelationClaims(Collection<EventPairRequest> pairs) {
                return pairs.stream()
                        .map(pair -> new RelationClaimEvidenceSet(pair, "f".repeat(64), claims))
                        .toList();
            }
        };
    }

    private static RelationClaimEvidence claim(UUID cause, UUID effect, String quote) {
        return new RelationClaimEvidence(
                UUID.randomUUID(),
                cause,
                effect,
                UUID.randomUUID(),
                UUID.randomUUID(),
                ARTICLE,
                "publisher",
                Instant.EPOCH,
                "en",
                "EXPLICIT",
                "pushing",
                "AUTHOR",
                null,
                false,
                null,
                quote,
                "a".repeat(64));
    }
}
