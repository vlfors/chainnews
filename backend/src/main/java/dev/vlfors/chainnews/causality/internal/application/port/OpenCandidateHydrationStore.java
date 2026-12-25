package dev.vlfors.chainnews.causality.internal.application.port;

import dev.vlfors.chainnews.events.causalendpoints.CausalEndpointReference;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

public interface OpenCandidateHydrationStore {
    Optional<ClaimedCandidate> claim(Instant now, Duration lease);

    void complete(ClaimedCandidate candidate, UUID hypothesisId, Instant completedAt);

    void fail(ClaimedCandidate candidate, String errorCode, Instant now, Duration retryDelay, int maxAttempts);

    record ClaimedCandidate(
            UUID candidateId,
            UUID propositionId,
            CausalEndpointReference source,
            CausalEndpointReference target,
            long lifecycleVersion,
            String discoveryChannel,
            int attemptCount) {}
}
