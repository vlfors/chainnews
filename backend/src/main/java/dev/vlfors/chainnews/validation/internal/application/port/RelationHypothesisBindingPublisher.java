package dev.vlfors.chainnews.validation.internal.application.port;

import dev.vlfors.chainnews.validation.internal.domain.CandidateDiscovery;
import dev.vlfors.chainnews.validation.internal.domain.HypothesisIdentity;

import java.time.Instant;
import java.util.UUID;

/** Writes the versioned pre-assessment binding {@code relation-hypothesis.registered.v1} to the outbox. */
public interface RelationHypothesisBindingPublisher {
    void registered(
            UUID hypothesisId,
            HypothesisIdentity identity,
            CandidateDiscovery discovery,
            UUID correlationId,
            UUID causationId,
            Instant registeredAt);
}
