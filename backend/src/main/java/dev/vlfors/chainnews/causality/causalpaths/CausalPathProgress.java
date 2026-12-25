package dev.vlfors.chainnews.causality.causalpaths;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** Durable orchestration state; terminal technical and semantic outcomes remain distinguishable. */
public record CausalPathProgress(
        UUID jobId,
        Status status,
        int alternativeCount,
        int pendingLegCount,
        UUID completedPathId,
        String lastErrorCode,
        Instant updatedAt) {
    public CausalPathProgress {
        Objects.requireNonNull(jobId);
        Objects.requireNonNull(status);
        Objects.requireNonNull(updatedAt);
        if (alternativeCount < 0 || pendingLegCount < 0) throw new IllegalArgumentException("negative path counts");
    }

    public enum Status {
        READY,
        PLANNING,
        REVIEWING,
        COMPLETED,
        NO_PATH,
        TECHNICAL_BLOCKED
    }
}
