package dev.vlfors.chainnews.events.internal.application.resolution.retrieval;

import dev.vlfors.chainnews.events.internal.application.port.ActiveEventAssignmentReader;

import java.util.Objects;

/**
 * Loads one assignment snapshot and groups mention hits into unique Events.
 *
 * <p><strong>Concurrency practice seam:</strong> concurrent workers may execute
 * this stateless service. A stale/mixed membership snapshot must cause retry,
 * not shared-memory locking.</p>
 */
public final class GroupCandidateEvents {

    private final ActiveEventAssignmentReader assignmentReader;
    private final CandidateEventGrouper grouper;

    public GroupCandidateEvents(ActiveEventAssignmentReader assignmentReader, CandidateEventGrouper grouper) {
        this.assignmentReader = Objects.requireNonNull(assignmentReader, "assignmentReader must not be null");
        this.grouper = Objects.requireNonNull(grouper, "grouper must not be null");
    }

    public CandidateRetrievalSnapshot execute(CandidateMentionRetrievalResult retrieval) {
        Objects.requireNonNull(retrieval, "retrieval must not be null");
        var mentionIds = retrieval.hits().stream()
                .map(RetrievedMentionCandidate::mentionId)
                .toList();
        var assignments = Objects.requireNonNull(
                assignmentReader.findActiveForMentions(mentionIds), "assignmentReader result must not be null");
        var grouping =
                grouper.group(retrieval.hits(), assignments, retrieval.policy().eventLimit());
        return new CandidateRetrievalSnapshot(
                retrieval.sourceIdentity(),
                retrieval.sourceEventType(),
                retrieval.policy(),
                retrieval.hits(),
                grouping.candidateEvents(),
                grouping.unassignedHits(),
                retrieval.rawTypeLabel(),
                retrieval.classificationState(),
                retrieval.classificationVersion());
    }
}
