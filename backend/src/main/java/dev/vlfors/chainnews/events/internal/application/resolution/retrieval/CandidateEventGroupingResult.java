package dev.vlfors.chainnews.events.internal.application.resolution.retrieval;

import java.util.List;
import java.util.Objects;

/**
 * Candidate Events plus concurrent-backlog hits with no active assignment.
 */
public record CandidateEventGroupingResult(
        List<CandidateEvent> candidateEvents, List<RetrievedMentionCandidate> unassignedHits) {

    public CandidateEventGroupingResult {
        candidateEvents = List.copyOf(Objects.requireNonNull(candidateEvents, "candidateEvents must not be null"));
        unassignedHits = List.copyOf(Objects.requireNonNull(unassignedHits, "unassignedHits must not be null"));
    }
}
