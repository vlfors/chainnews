package dev.vlfors.chainnews.causality.internal.domain;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Immutable audit record of one model tier's review of a causal hypothesis. */
public record CausalModelReview(
        UUID reviewId,
        UUID hypothesisId,
        UUID candidateId,
        UUID analysisId,
        UUID previousReviewId,
        CausalModelTier tier,
        String model,
        String promptVersion,
        String schemaVersion,
        String inputFingerprint,
        CausalModelReviewOutcome outcome,
        CausalModelRelationType relationType,
        Double confidence,
        List<String> escalationReasonCodes,
        List<String> decisionReasonCodes,
        List<String> hardBlockCodes,
        List<String> evidenceIds,
        String temporalBasis,
        String mechanismStatus,
        String alternativeCauseAssessment,
        String rationale,
        Instant reviewedAt,
        UUID correlationId,
        UUID causationId,
        FinalAdjudication finalAdjudication) {
    public CausalModelReview(
            UUID reviewId,
            UUID hypothesisId,
            UUID candidateId,
            UUID analysisId,
            UUID previousReviewId,
            CausalModelTier tier,
            String model,
            String promptVersion,
            String schemaVersion,
            String inputFingerprint,
            CausalModelReviewOutcome outcome,
            CausalModelRelationType relationType,
            Double confidence,
            List<String> escalationReasonCodes,
            List<String> decisionReasonCodes,
            List<String> hardBlockCodes,
            List<String> evidenceIds,
            String temporalBasis,
            String mechanismStatus,
            String alternativeCauseAssessment,
            String rationale,
            Instant reviewedAt) {
        this(
                reviewId,
                hypothesisId,
                candidateId,
                analysisId,
                previousReviewId,
                tier,
                model,
                promptVersion,
                schemaVersion,
                inputFingerprint,
                outcome,
                relationType,
                confidence,
                escalationReasonCodes,
                decisionReasonCodes,
                hardBlockCodes,
                evidenceIds,
                temporalBasis,
                mechanismStatus,
                alternativeCauseAssessment,
                rationale,
                reviewedAt,
                hypothesisId,
                reviewId,
                null);
    }

    public CausalModelReview {
        Objects.requireNonNull(reviewId, "reviewId must not be null");
        Objects.requireNonNull(hypothesisId, "hypothesisId must not be null");
        Objects.requireNonNull(candidateId, "candidateId must not be null");
        Objects.requireNonNull(analysisId, "analysisId must not be null");
        Objects.requireNonNull(tier, "tier must not be null");
        model = required(model, "model");
        promptVersion = required(promptVersion, "promptVersion");
        schemaVersion = required(schemaVersion, "schemaVersion");
        inputFingerprint = required(inputFingerprint, "inputFingerprint");
        Objects.requireNonNull(outcome, "outcome must not be null");
        if ((outcome == CausalModelReviewOutcome.LLM_ACCEPT) != (relationType != null)) {
            throw new IllegalArgumentException("only an accepted review has a relation type");
        }
        if (confidence != null && (!Double.isFinite(confidence) || confidence < 0 || confidence > 1)) {
            throw new IllegalArgumentException("confidence must be within [0,1]");
        }
        escalationReasonCodes = codes(escalationReasonCodes, "escalationReasonCodes");
        decisionReasonCodes = codes(decisionReasonCodes, "decisionReasonCodes");
        hardBlockCodes = codes(hardBlockCodes, "hardBlockCodes");
        Objects.requireNonNull(reviewedAt, "reviewedAt must not be null");
        if (outcome == CausalModelReviewOutcome.TECHNICAL_BLOCKED && hardBlockCodes.isEmpty()) {
            throw new IllegalArgumentException("technical block requires hardBlockCodes");
        }
        if (outcome != CausalModelReviewOutcome.TECHNICAL_BLOCKED && !hardBlockCodes.isEmpty()) {
            throw new IllegalArgumentException("only technical blocks may have hardBlockCodes");
        }
        evidenceIds = codes(evidenceIds, "evidenceIds");
        if (outcome == CausalModelReviewOutcome.TECHNICAL_BLOCKED) {
            if (!evidenceIds.isEmpty()
                    || temporalBasis != null
                    || mechanismStatus != null
                    || alternativeCauseAssessment != null
                    || rationale != null) {
                throw new IllegalArgumentException("technical blocks have no model assessment fields");
            }
        } else {
            if (evidenceIds.isEmpty()) throw new IllegalArgumentException("model review requires evidenceIds");
            temporalBasis = required(temporalBasis, "temporalBasis");
            mechanismStatus = required(mechanismStatus, "mechanismStatus");
            alternativeCauseAssessment = required(alternativeCauseAssessment, "alternativeCauseAssessment");
            rationale = required(rationale, "rationale");
            if (rationale.length() > 400) throw new IllegalArgumentException("rationale exceeds 400 characters");
        }
        // Older immutable review JSON predates trace fields; deterministic fallbacks keep it readable.
        correlationId = correlationId == null ? hypothesisId : correlationId;
        causationId = causationId == null ? reviewId : causationId;
    }

    private static String required(String value, String name) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(name + " must not be blank");
        return value.strip();
    }

    private static List<String> codes(List<String> values, String name) {
        Objects.requireNonNull(values, name + " must not be null");
        if (values.stream().anyMatch(value -> value == null || value.isBlank())) {
            throw new IllegalArgumentException(name + " must contain non-blank values");
        }
        return values.stream().map(String::strip).distinct().sorted().toList();
    }
}
