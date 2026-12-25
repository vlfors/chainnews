package dev.vlfors.chainnews.causality.internal.adapter.messaging;

import tools.jackson.databind.JsonNode;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Safe defer context emitted by validation; article text and raw LLM output are not transported. */
record ModelReviewRequestedMessage(
        UUID messageId,
        Integer schemaVersion,
        UUID decisionId,
        Long decisionVersion,
        UUID hypothesisId,
        UUID analysisId,
        UUID candidateId,
        Long targetGeneration,
        UUID sourceEventId,
        UUID targetEventId,
        List<String> reasonCodes,
        JsonNode verificationReport,
        String inputFingerprint,
        UUID correlationId,
        UUID causationId,
        Instant requestedAt) {}
