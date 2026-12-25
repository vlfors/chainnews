package dev.vlfors.chainnews.candidates.internal.application.port;

import dev.vlfors.chainnews.events.causalendpoints.CausalEndpointDiscoveryReader;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public interface CandidateSemanticHypothesisStore {
    List<Outcome> apply(
            UUID runId,
            CausalEndpointDiscoveryReader.SearchResult search,
            int selectionLimit,
            double minimumSimilarity,
            UUID correlationId,
            UUID causationId,
            Instant occurredAt);

    List<Outcome> applyImpact(
            UUID runId,
            CausalEndpointDiscoveryReader.SearchResult search,
            int selectionLimit,
            UUID correlationId,
            UUID causationId,
            Instant occurredAt);

    enum Outcome {
        APPLIED,
        UNCHANGED,
        RANKED_OUT
    }
}
