package dev.vlfors.chainnews.graph.internal.application.port;

import dev.vlfors.chainnews.graph.internal.application.port.GraphProjectionStore.ClaimQuote;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Current article claims that state the hypothesis direction {@code source → target}: the verbatim
 * quote and the article it comes from. Read from PostgreSQL, so live projection and rebuild agree.
 */
public interface HypothesisClaimQuotes {
    HypothesisClaimQuotes NONE = pairs -> Map.of();

    /** Quotes per directed pair, ordered by claim id; a pair without claims is absent. */
    Map<Pair, List<ClaimQuote>> find(Collection<Pair> pairs);

    record Pair(UUID sourceEventId, UUID targetEventId) {
        public Pair {
            Objects.requireNonNull(sourceEventId, "sourceEventId");
            Objects.requireNonNull(targetEventId, "targetEventId");
        }
    }
}
