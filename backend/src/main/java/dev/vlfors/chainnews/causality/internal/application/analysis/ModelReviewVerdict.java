package dev.vlfors.chainnews.causality.internal.application.analysis;

import dev.vlfors.chainnews.causality.internal.domain.CausalModelReviewOutcome;
import dev.vlfors.chainnews.causality.internal.domain.CausalModelRelationType;
import dev.vlfors.chainnews.causality.internal.domain.FinalAdjudication;

import java.util.List;
import java.util.Objects;

/** Schema-validated semantic verdict from Terra or Sol; technical errors are exceptions, not verdicts. */
public record ModelReviewVerdict(
        CausalModelReviewOutcome outcome,
        CausalModelRelationType relationType,
        double confidence,
        List<String> reasonCodes,
        List<String> evidenceIds,
        String temporalBasis,
        String mechanismStatus,
        String alternativeCauseAssessment,
        String rationale,
        FinalAdjudication finalAdjudication) {
    public ModelReviewVerdict(
            CausalModelReviewOutcome outcome,
            CausalModelRelationType relationType,
            double confidence,
            List<String> reasonCodes,
            List<String> evidenceIds,
            String temporalBasis,
            String mechanismStatus,
            String alternativeCauseAssessment,
            String rationale) {
        this(
                outcome,
                relationType,
                confidence,
                reasonCodes,
                evidenceIds,
                temporalBasis,
                mechanismStatus,
                alternativeCauseAssessment,
                rationale,
                null);
    }

    public ModelReviewVerdict {
        Objects.requireNonNull(outcome, "outcome must not be null");
        if (outcome == CausalModelReviewOutcome.TECHNICAL_BLOCKED) {
            throw new IllegalArgumentException("the model cannot return a technical block");
        }
        if ((outcome == CausalModelReviewOutcome.LLM_ACCEPT) != (relationType != null)) {
            throw new IllegalArgumentException("only an accepted review has a relation type");
        }
        if (!Double.isFinite(confidence) || confidence < 0 || confidence > 1) {
            throw new IllegalArgumentException("confidence must be within [0, 1]");
        }
        reasonCodes = List.copyOf(Objects.requireNonNull(reasonCodes));
        if (reasonCodes.isEmpty() || reasonCodes.stream().anyMatch(code -> code == null || code.isBlank())) {
            throw new IllegalArgumentException("reasonCodes must be non-empty and non-blank");
        }
        evidenceIds = List.copyOf(Objects.requireNonNull(evidenceIds));
        if (evidenceIds.isEmpty() || evidenceIds.stream().anyMatch(code -> code == null || code.isBlank())) {
            throw new IllegalArgumentException("evidenceIds must be non-empty and non-blank");
        }
        temporalBasis = required(temporalBasis, "temporalBasis");
        mechanismStatus = required(mechanismStatus, "mechanismStatus");
        alternativeCauseAssessment = required(alternativeCauseAssessment, "alternativeCauseAssessment");
        rationale = required(rationale, "rationale");
        if (rationale.length() > 400) throw new IllegalArgumentException("rationale exceeds 400 characters");
        if (finalAdjudication != null
                && (finalAdjudication.outcome() != outcome || finalAdjudication.relationType() != relationType)) {
            throw new IllegalArgumentException("the final verdict and the review outcome disagree");
        }
    }

    private static String required(String value, String name) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(name + " must be non-blank");
        return value.strip();
    }
}
