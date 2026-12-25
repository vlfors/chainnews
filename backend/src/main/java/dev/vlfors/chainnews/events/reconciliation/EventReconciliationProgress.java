package dev.vlfors.chainnews.events.reconciliation;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

public record EventReconciliationProgress(
        UUID operationId,
        long operationVersion,
        Status status,
        int completedMoves,
        int totalMoves,
        int attemptCount,
        String lastErrorCode,
        Instant updatedAt) {
    public EventReconciliationProgress {
        Objects.requireNonNull(operationId);
        Objects.requireNonNull(status);
        Objects.requireNonNull(updatedAt);
        if (operationVersion <= 0
                || completedMoves < 0
                || totalMoves <= 0
                || completedMoves > totalMoves
                || attemptCount < 0) throw new IllegalArgumentException("invalid reconciliation progress");
        if ((status == Status.COMPLETED) != (completedMoves == totalMoves)) {
            throw new IllegalArgumentException("COMPLETED must include every move");
        }
    }

    public enum Status {
        PENDING,
        RUNNING,
        COMPLETED
    }
}
