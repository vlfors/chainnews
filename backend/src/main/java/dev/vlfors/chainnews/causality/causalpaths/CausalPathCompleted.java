package dev.vlfors.chainnews.causality.causalpaths;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Header-complete path result delivered to the REL-130 validation ledger. */
public record CausalPathCompleted(
        UUID messageId,
        int schemaVersion,
        UUID jobId,
        UUID pathId,
        long pathVersion,
        UUID sourceEventId,
        UUID targetEventId,
        Status status,
        String materialFingerprint,
        List<Step> steps,
        UUID correlationId,
        UUID causationId,
        Instant completedAt) {
    public static final String TOPIC = "causal-path.completed.v1";

    public CausalPathCompleted {
        Objects.requireNonNull(messageId);
        Objects.requireNonNull(jobId);
        Objects.requireNonNull(pathId);
        Objects.requireNonNull(sourceEventId);
        Objects.requireNonNull(targetEventId);
        Objects.requireNonNull(status);
        Objects.requireNonNull(materialFingerprint);
        Objects.requireNonNull(correlationId);
        Objects.requireNonNull(causationId);
        Objects.requireNonNull(completedAt);
        steps = List.copyOf(steps);
        if (schemaVersion != 1 || pathVersion <= 0 || steps.size() < 2 || steps.size() > 4) {
            throw new IllegalArgumentException("invalid completed causal path");
        }
    }

    public enum Status {
        ACTIVE,
        REVOKED
    }

    public record Step(
            int position,
            UUID causeEventId,
            UUID effectEventId,
            UUID candidateId,
            UUID reviewId,
            String evidenceLevel,
            List<String> evidenceIds) {
        public Step {
            Objects.requireNonNull(causeEventId);
            Objects.requireNonNull(effectEventId);
            Objects.requireNonNull(candidateId);
            Objects.requireNonNull(reviewId);
            Objects.requireNonNull(evidenceLevel);
            evidenceIds = List.copyOf(evidenceIds);
            if (position <= 0 || causeEventId.equals(effectEventId) || evidenceIds.isEmpty()) {
                throw new IllegalArgumentException("invalid completed path step");
            }
        }
    }
}
