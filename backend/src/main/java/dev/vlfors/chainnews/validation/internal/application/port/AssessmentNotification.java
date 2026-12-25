package dev.vlfors.chainnews.validation.internal.application.port;

import java.util.Objects;
import java.util.UUID;

/**
 * Envelope of {@code causal-assessment.completed.v2}: a notification only. Its header must match
 * the detail read through the public reader.
 */
public record AssessmentNotification(
        UUID messageId,
        int schemaVersion,
        UUID analysisId,
        UUID hypothesisId,
        UUID candidateId,
        long candidateLifecycleVersion,
        String evaluationFingerprint,
        UUID runId,
        long targetGeneration,
        UUID sourceEventId,
        UUID targetEventId,
        String inputFingerprint,
        String contextFingerprint,
        UUID correlationId,
        UUID causationId) {
    public AssessmentNotification {
        Objects.requireNonNull(messageId, "messageId must not be null");
        Objects.requireNonNull(analysisId, "analysisId must not be null");
    }
}
