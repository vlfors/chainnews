package dev.vlfors.chainnews.causality.internal.application.analysis;

import dev.vlfors.chainnews.causality.internal.domain.CausalModelTier;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Durable request to have the next model tier adjudicate one immutable analysis. */
public record ModelReviewRequest(
        UUID requestId,
        UUID decisionId,
        UUID hypothesisId,
        UUID analysisId,
        UUID candidateId,
        UUID sourceEventId,
        UUID targetEventId,
        UUID previousReviewId,
        String inputFingerprint,
        CausalModelTier nextTier,
        List<String> escalationReasonCodes,
        Instant requestedAt,
        UUID correlationId,
        UUID causationId) {
    public ModelReviewRequest(
            UUID requestId,
            UUID decisionId,
            UUID hypothesisId,
            UUID analysisId,
            UUID candidateId,
            UUID sourceEventId,
            UUID targetEventId,
            UUID previousReviewId,
            String inputFingerprint,
            CausalModelTier nextTier,
            List<String> escalationReasonCodes,
            Instant requestedAt) {
        this(
                requestId,
                decisionId,
                hypothesisId,
                analysisId,
                candidateId,
                sourceEventId,
                targetEventId,
                previousReviewId,
                inputFingerprint,
                nextTier,
                escalationReasonCodes,
                requestedAt,
                decisionId,
                decisionId);
    }

    public ModelReviewRequest {
        Objects.requireNonNull(requestId, "requestId must not be null");
        Objects.requireNonNull(decisionId, "decisionId must not be null");
        Objects.requireNonNull(hypothesisId, "hypothesisId must not be null");
        Objects.requireNonNull(analysisId, "analysisId must not be null");
        Objects.requireNonNull(candidateId, "candidateId must not be null");
        Objects.requireNonNull(sourceEventId, "sourceEventId must not be null");
        Objects.requireNonNull(targetEventId, "targetEventId must not be null");
        if (sourceEventId.equals(targetEventId)) throw new IllegalArgumentException("review pair must be directed");
        if (inputFingerprint == null || !inputFingerprint.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("inputFingerprint must be a sha-256 hex value");
        }
        Objects.requireNonNull(nextTier, "nextTier must not be null");
        escalationReasonCodes = List.copyOf(Objects.requireNonNull(escalationReasonCodes));
        if (escalationReasonCodes.isEmpty()
                || escalationReasonCodes.stream().anyMatch(code -> code == null || code.isBlank())) {
            throw new IllegalArgumentException("escalationReasonCodes must be non-empty and non-blank");
        }
        Objects.requireNonNull(requestedAt, "requestedAt must not be null");
        Objects.requireNonNull(correlationId, "correlationId must not be null");
        Objects.requireNonNull(causationId, "causationId must not be null");
    }
}
