package dev.vlfors.chainnews.candidates.targetrefresh;

import java.util.UUID;

/**
 * REL-83: one stale causal group asks Candidate Search to publish a newer manifest of the same target.
 * The call joins the caller's transaction. A repeated {@code groupId} does not dirty the target again.
 */
public interface CandidateTargetRefresh {

    enum Outcome {
        REQUESTED,
        SKIPPED_ALREADY_DIRTY,
        SKIPPED_NEWER_MANIFEST,
        DUPLICATE
    }

    Outcome request(UUID targetEventId, long staleTargetGeneration, UUID groupId, UUID correlationId);
}
