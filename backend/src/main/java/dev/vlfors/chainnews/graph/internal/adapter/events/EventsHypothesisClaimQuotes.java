package dev.vlfors.chainnews.graph.internal.adapter.events;

import dev.vlfors.chainnews.events.causalcontext.CausalAnalysisContextReader;
import dev.vlfors.chainnews.events.causalcontext.EventPairRequest;
import dev.vlfors.chainnews.graph.internal.application.port.GraphProjectionStore.ClaimQuote;
import dev.vlfors.chainnews.graph.internal.application.port.HypothesisClaimQuotes;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/**
 * Reuses the claims Causal Analysis reads: claims of ACTIVE links only, so a DEFERRED or removed link
 * leaves the hypothesis without a quote. Only the claims stating {@code source → target} are kept.
 */
@Component
class EventsHypothesisClaimQuotes implements HypothesisClaimQuotes {
    private final CausalAnalysisContextReader reader;

    EventsHypothesisClaimQuotes(CausalAnalysisContextReader reader) {
        this.reader = reader;
    }

    @Override
    public Map<Pair, List<ClaimQuote>> find(Collection<Pair> pairs) {
        var wanted = new LinkedHashSet<>(pairs);
        if (wanted.isEmpty()) return Map.of();
        var requests = wanted.stream()
                .map(pair -> new EventPairRequest(pair.sourceEventId(), pair.targetEventId()))
                .toList();
        var quotes = new HashMap<Pair, List<ClaimQuote>>();
        for (var set : reader.findRelationClaims(requests)) {
            for (var claim : set.claims()) {
                var pair = new Pair(claim.causeEventId(), claim.effectEventId());
                if (wanted.contains(pair)) {
                    var list = quotes.computeIfAbsent(pair, ignored -> new ArrayList<>());
                    var quote = new ClaimQuote(claim.articleId(), claim.quote());
                    if (!list.contains(quote)) list.add(quote);
                }
            }
        }
        var result = new HashMap<Pair, List<ClaimQuote>>();
        quotes.forEach((pair, list) -> result.put(pair, List.copyOf(list)));
        return Map.copyOf(result);
    }
}
