package dev.vlfors.chainnews.validation.internal.adapter.messaging;

import java.util.UUID;

/** Fields of {@code causal-assessment.completed.v2} that validation relies on; the rest is detail. */
record AssessmentCompletedMessage(
        UUID messageId,
        Integer schemaVersion,
        UUID analysisId,
        UUID hypothesisId,
        UUID candidateId,
        Long lifecycleVersion,
        String evaluationFingerprint,
        UUID runId,
        Long targetGeneration,
        UUID sourceEventId,
        UUID targetEventId,
        String inputFingerprint,
        String contextFingerprint,
        Boolean trusted,
        UUID correlationId,
        UUID causationId) {}
