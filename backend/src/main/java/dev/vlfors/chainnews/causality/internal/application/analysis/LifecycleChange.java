package dev.vlfors.chainnews.causality.internal.application.analysis;

import dev.vlfors.chainnews.causality.internal.domain.CausalFingerprint;

import java.util.Objects;
import java.util.UUID;

/** Selected or invalidated lifecycle step of a stable candidate pair. */
public record LifecycleChange(
        Type type,
        UUID candidateId,
        UUID sourceEventId,
        UUID targetEventId,
        long lifecycleVersion,
        String evaluationFingerprint) {
    public enum Type {
        SELECTED,
        INVALIDATED
    }

    public LifecycleChange {
        Objects.requireNonNull(type, "type must not be null");
        Objects.requireNonNull(candidateId, "candidateId must not be null");
        Objects.requireNonNull(sourceEventId, "sourceEventId must not be null");
        Objects.requireNonNull(targetEventId, "targetEventId must not be null");
        if (sourceEventId.equals(targetEventId)) throw new IllegalArgumentException("source equals target");
        if (lifecycleVersion <= 0) throw new IllegalArgumentException("lifecycleVersion must be positive");
        CausalFingerprint.require(evaluationFingerprint, "evaluationFingerprint");
    }

    /** Immutable payload identity; the same lifecycle version with another value is a contract error. */
    public String payloadFingerprint() {
        return CausalFingerprint.sha256(type + "|" + candidateId + "|" + sourceEventId + "|" + targetEventId + "|"
                + lifecycleVersion + "|" + evaluationFingerprint);
    }
}
