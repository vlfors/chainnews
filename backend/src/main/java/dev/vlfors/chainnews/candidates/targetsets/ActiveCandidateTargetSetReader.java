package dev.vlfors.chainnews.candidates.targetsets;

/**
 * Paged export of the manifest of every active target run, identical to the online
 * {@link CandidateTargetSet#EVENT_TYPE} payload except for a deterministic bootstrap messageId.
 */
public interface ActiveCandidateTargetSetReader {
    ActiveCandidateTargetSetPage readAfter(String cursor, int pageSize);
}
