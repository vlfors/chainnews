package dev.vlfors.chainnews.validation.acceptedrelations;

import java.util.Optional;
import java.util.UUID;

/** Authoritative active relation lookup; PostgreSQL, never the graph projection. */
public interface ActiveEventRelationReader {
    Optional<EventRelationView> activeForHypothesis(UUID hypothesisId);

    Optional<EventRelationView> activeBetween(UUID sourceEventId, UUID targetEventId);
}
