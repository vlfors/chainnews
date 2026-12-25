package dev.vlfors.chainnews.candidates.internal.application.port;

import dev.vlfors.chainnews.candidates.internal.domain.CandidateEventFacts;

import java.util.Optional;
import java.util.UUID;

public interface CandidateEventFactsStore {
    ProjectionOutcome apply(UUID messageId, CandidateEventFacts facts);

    Optional<CandidateEventFacts> find(UUID eventId);

    enum ProjectionOutcome {
        APPLIED,
        AUDIT_ONLY,
        STALE,
        DUPLICATE
    }
}
