package dev.vlfors.chainnews.causality.internal.adapter.messaging;

import java.util.UUID;

/** Fields of {@code relation-hypothesis.registered.v1} that causality relies on. */
record HypothesisRegisteredMessage(
        UUID messageId,
        Integer schemaVersion,
        UUID hypothesisId,
        UUID candidateId,
        Long candidateLifecycleVersion,
        String evaluationFingerprint,
        UUID runId,
        Long targetGeneration,
        UUID sourceEventId,
        UUID targetEventId,
        String relationFamily,
        String discoveryFingerprint) {}
