package dev.vlfors.chainnews.validation.internal.adapter.messaging;

import java.time.Instant;
import java.util.UUID;

record OpenCausalDecisionCompletedMessage(
        UUID messageId,
        Integer schemaVersion,
        UUID analysisId,
        UUID openHypothesisId,
        UUID correlationId,
        UUID causationId,
        Instant decidedAt) {}
