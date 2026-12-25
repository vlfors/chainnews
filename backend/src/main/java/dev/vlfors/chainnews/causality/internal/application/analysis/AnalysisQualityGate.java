package dev.vlfors.chainnews.causality.internal.application.analysis;

import dev.vlfors.chainnews.causality.internal.domain.CausalAssessment;
import dev.vlfors.chainnews.causality.internal.domain.MechanismStep;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * Deterministic escalation decision for a semantically valid group. Missing candidates are
 * semantic failures handled by re-drive, never quality outcomes.
 */
public final class AnalysisQualityGate {
    private final AnalysisSettings settings;

    public AnalysisQualityGate(AnalysisSettings settings) {
        this.settings = settings;
    }

    /** Safe quality codes; empty means the group passes. */
    public List<String> evaluate(
            Collection<CausalAssessment> assessments, boolean repaired, boolean unusedNextTierEvidence) {
        var codes = new ArrayList<String>();
        if (repaired) codes.add("SCHEMA_REPAIRED");
        for (var assessment : assessments) {
            if (assessment.conclusion() == CausalAssessment.Conclusion.SUPPORTED
                    && assessment.mechanismChain().stream().noneMatch(MechanismStep::evidenceBacked)) {
                codes.add("SUPPORTED_WITHOUT_EVIDENCE_BACKED_STEP");
            }
            if (!assessment.mechanismChain().isEmpty()
                    && assessment.mechanismChain().stream()
                            .allMatch(step -> step.support() == MechanismStep.Support.HYPOTHETICAL)
                    && assessment.confidence() >= settings.qualityHighConfidenceThreshold()) {
                codes.add("HYPOTHETICAL_HIGH_CONFIDENCE");
            }
            if (!assessment.supporting().isEmpty()
                    && !assessment.counter().isEmpty()
                    && assessment.uncertainties().isEmpty()
                    && assessment.uncertaintyCodes().isEmpty()) {
                codes.add("HIDDEN_CONFLICT");
            }
            if ((assessment.conclusion() == CausalAssessment.Conclusion.UNDETERMINED
                            || assessment.reasonCodes().contains("INSUFFICIENT_EVIDENCE"))
                    && unusedNextTierEvidence
                    && settings.escalateInsufficientWithUnusedEvidence()) {
                codes.add("INSUFFICIENT_WITH_UNUSED_EVIDENCE");
            }
        }
        return codes.stream().distinct().sorted().toList();
    }
}
