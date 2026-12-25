package dev.vlfors.chainnews.causality.internal.adapter.messaging;

import java.util.UUID;

/** Fields of {@code causal-candidate.selected.v1} / {@code invalidated.v1} that causality relies on. */
record CandidateLifecycleMessage(
        UUID messageId,
        UUID candidateId,
        UUID sourceEventId,
        UUID targetEventId,
        Long lifecycleVersion,
        String evaluationFingerprint,
        Integer schemaVersion) {}
