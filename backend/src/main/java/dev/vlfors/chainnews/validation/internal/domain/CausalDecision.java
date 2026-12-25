package dev.vlfors.chainnews.validation.internal.domain;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Immutable policy decision. A policy correction creates a new decision; the semantic key is
 * {@code (analysisId, verification, scoring, decision policy versions)}. {@code decisionVersion}
 * is monotonic per hypothesis and assigned under the hypothesis lock.
 */
public record CausalDecision(
        UUID decisionId,
        long decisionVersion,
        UUID hypothesisId,
        UUID analysisId,
        UUID candidateId,
        long targetGeneration,
        DecisionOutcome outcome,
        RelationType recommendedRelationType,
        RelationType acceptedRelationType,
        Authority authority,
        VerificationReport verificationReport,
        DecisionSupportProfile supportProfile,
        List<ReasonCode> reasonCodes,
        String verificationPolicyVersion,
        String scoringPolicyVersion,
        String decisionPolicyVersion,
        String inputFingerprint,
        Instant decidedAt,
        UUID reviewId) {
    public CausalDecision(
            UUID decisionId,
            long decisionVersion,
            UUID hypothesisId,
            UUID analysisId,
            UUID candidateId,
            long targetGeneration,
            DecisionOutcome outcome,
            RelationType recommendedRelationType,
            RelationType acceptedRelationType,
            Authority authority,
            VerificationReport verificationReport,
            DecisionSupportProfile supportProfile,
            List<ReasonCode> reasonCodes,
            String verificationPolicyVersion,
            String scoringPolicyVersion,
            String decisionPolicyVersion,
            String inputFingerprint,
            Instant decidedAt) {
        this(
                decisionId,
                decisionVersion,
                hypothesisId,
                analysisId,
                candidateId,
                targetGeneration,
                outcome,
                recommendedRelationType,
                acceptedRelationType,
                authority,
                verificationReport,
                supportProfile,
                reasonCodes,
                verificationPolicyVersion,
                scoringPolicyVersion,
                decisionPolicyVersion,
                inputFingerprint,
                decidedAt,
                null);
    }

    public enum Authority {
        POLICY,
        LLM,
        HUMAN
    }

    public CausalDecision {
        Objects.requireNonNull(decisionId, "decisionId must not be null");
        if (decisionVersion <= 0 || targetGeneration <= 0)
            throw new IllegalArgumentException("invalid decision versions");
        Objects.requireNonNull(hypothesisId, "hypothesisId must not be null");
        Objects.requireNonNull(analysisId, "analysisId must not be null");
        Objects.requireNonNull(outcome, "outcome must not be null");
        if ((outcome == DecisionOutcome.ACCEPT) != (acceptedRelationType != null)) {
            throw new IllegalArgumentException("only ACCEPT has an accepted relation type");
        }
        if (authority == Authority.HUMAN) throw new IllegalArgumentException("human authority is not supported");
        if ((authority == Authority.LLM) != (reviewId != null)) {
            throw new IllegalArgumentException("only an LLM decision must reference its model review");
        }
        Objects.requireNonNull(verificationReport, "verificationReport must not be null");
        Objects.requireNonNull(supportProfile, "supportProfile must not be null");
        reasonCodes = reasonCodes.stream().distinct().sorted().toList();
        if (reasonCodes.isEmpty()) throw new IllegalArgumentException("a decision needs reason codes");
        Objects.requireNonNull(verificationPolicyVersion, "verificationPolicyVersion must not be null");
        if (!scoringPolicyVersion.equals(supportProfile.scoringPolicyVersion())
                || !verificationPolicyVersion.equals(verificationReport.verificationPolicyVersion())) {
            throw new IllegalArgumentException("policy versions do not match the report and profile");
        }
        Objects.requireNonNull(decisionPolicyVersion, "decisionPolicyVersion must not be null");
        ValidationFingerprint.require(inputFingerprint, "inputFingerprint");
        Objects.requireNonNull(decidedAt, "decidedAt must not be null");
    }
}
