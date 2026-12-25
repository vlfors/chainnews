package dev.vlfors.chainnews.candidates.internal.application.generation;

import java.util.UUID;

/** One run stored two rows for the same source or the same rank. This is not a transient database error. */
public final class CandidateSelectionInvariantException extends IllegalStateException {
    private final UUID runId;
    private final UUID targetId;
    private final UUID sourceId;
    private final String reason;

    public CandidateSelectionInvariantException(UUID runId, UUID targetId, UUID sourceId, String reason) {
        super("candidate selection invariant runId=%s targetId=%s sourceId=%s reason=%s"
                .formatted(runId, targetId, sourceId, reason));
        this.runId = runId;
        this.targetId = targetId;
        this.sourceId = sourceId;
        this.reason = reason;
    }

    public UUID runId() {
        return runId;
    }

    public UUID targetId() {
        return targetId;
    }

    public UUID sourceId() {
        return sourceId;
    }

    public String reason() {
        return reason;
    }
}
