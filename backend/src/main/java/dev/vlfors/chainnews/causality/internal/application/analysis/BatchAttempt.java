package dev.vlfors.chainnews.causality.internal.application.analysis;

import java.time.Instant;
import java.util.UUID;

/** Append-only audit of one provider attempt for a batch. */
public record BatchAttempt(
        UUID attemptId,
        UUID batchId,
        ModelRoute route,
        Status status,
        ProviderCall call,
        String errorCode,
        Instant createdAt) {
    public enum Status {
        SUCCEEDED,
        PARTIAL,
        ESCALATED,
        INVALID_ENVELOPE,
        PROVIDER_FAILED
    }
}
