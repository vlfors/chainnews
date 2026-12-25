package dev.vlfors.chainnews.causality.internal.application.analysis;

import dev.vlfors.chainnews.causality.analysisresults.CausalPublicationPolicy;
import dev.vlfors.chainnews.causality.analysisresults.OpenAssessmentVerification;
import dev.vlfors.chainnews.causality.analysisresults.PropositionAwareDossier;
import dev.vlfors.chainnews.causality.internal.domain.CausalAssessment;
import dev.vlfors.chainnews.causality.internal.domain.CausalModelRelationType;
import dev.vlfors.chainnews.causality.internal.domain.CausalModelReviewOutcome;
import dev.vlfors.chainnews.causality.internal.domain.EvidenceLink;
import dev.vlfors.chainnews.causality.internal.domain.FinalAdjudication;
import dev.vlfors.chainnews.causality.internal.domain.MechanismStep;
import dev.vlfors.chainnews.causality.internal.domain.TemporalAssessment;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

final class OpenAssessmentVerifier {
    private OpenAssessmentVerifier() {}

    private static final Set<String> BLOCKING_UNCERTAINTY =
            Set.of("CONFOUNDER_POSSIBLE", "ENTITY_AMBIGUOUS", "EVIDENCE_CONFLICT", "MECHANISM_SPECULATIVE");

    static OpenAssessmentVerification verify(
            PropositionAwareDossier dossier,
            CausalAssessment assessment,
            CausalPublicationPolicy.InputState inputState,
            CausalAssessment.Limits limits) {
        var reasons = new ArrayList<String>();
        var violations = assessment.violations(dossier.evidenceIds(), limits);
        if (!violations.isEmpty()) reasons.add("EVIDENCE_CONTRACT_INVALID");
        reasons.addAll(violations);
        var conclusion = CausalPublicationPolicy.Conclusion.valueOf(
                assessment.conclusion().name());
        var publication = CausalPublicationPolicy.decide(dossier.hypothesis(), conclusion, inputState);
        if (!publication.publishable()) reasons.add(publication.reason());
        var current = inputState == CausalPublicationPolicy.InputState.CURRENT_VALID;
        var publishable = violations.isEmpty() && publication.publishable();
        var publicationReason = violations.isEmpty() ? publication.reason() : "EVIDENCE_CONTRACT_INVALID";
        return OpenAssessmentVerification.capture(
                assessment.conclusion().name(), violations.isEmpty(), current, publishable, publicationReason, reasons);
    }

    /** Promote a complete Luna finding using the evidence links that were validated against this dossier. */
    static FinalAdjudication terminalVerdict(
            PropositionAwareDossier dossier,
            CausalAssessment assessment,
            OpenAssessmentVerification verification,
            TemporalAssessment timing) {
        if (!verification.evidenceContractValid()) return null;
        var rationale = assessment.rationale();
        var counter = assessment.counter().stream()
                .filter(link -> link.strength() != EvidenceLink.Strength.WEAK)
                .toList();
        if (assessment.conclusion() == CausalAssessment.Conclusion.NOT_SUPPORTED
                && counter.stream()
                        .anyMatch(link -> link.position() == EvidenceLink.Position.CONTRADICTS
                                && link.targetKind() == EvidenceLink.TargetKind.RELATION)) {
            return new FinalAdjudication(
                    CausalModelReviewOutcome.LLM_REJECT,
                    null,
                    FinalAdjudication.EvidenceLevel.HYPOTHESIZED,
                    FinalAdjudication.Direction.UNRESOLVED,
                    List.of(),
                    List.of(),
                    counter.stream().map(EvidenceLink::evidenceId).toList(),
                    List.of(),
                    List.of(),
                    FinalAdjudication.TemporalAssessment.UNRESOLVED,
                    List.of(),
                    rationale);
        }
        if (!verification.publishable()
                || assessment.recommendedRelationType() == null
                || !assessment
                        .recommendedRelationType()
                        .name()
                        .equals(dossier.hypothesis().proposition().operator().name())
                || !counter.isEmpty()
                || assessment.uncertaintyCodes().stream().anyMatch(BLOCKING_UNCERTAINTY::contains)
                || assessment.reasonCodes().stream()
                        .anyMatch(Set.of(
                                "EVIDENCE_CONFLICT",
                                "INSUFFICIENT_EVIDENCE",
                                "MISSING_GROUNDED_CONTEXT",
                                "IMPLAUSIBLE",
                                "TEMPORAL_INCOMPATIBLE")::contains)
                || assessment.alternativeCauses().stream()
                        .anyMatch(alternative -> switch (alternative.relativePlausibility()) {
                            case COMPARABLE, HIGHER -> true;
                            default -> false;
                        })) return null;
        var supported = assessment.supporting().stream()
                .filter(link -> link.strength() != EvidenceLink.Strength.WEAK)
                .toList();
        var supportingIds =
                supported.stream().map(EvidenceLink::evidenceId).distinct().toList();
        var snapshot = dossier.hypothesis();
        var claim = supportingIds.contains(snapshot.proposition().materialFingerprint())
                && !snapshot.sourceClaimIds().isEmpty();
        var mentions = dossier.evidenceCatalog().stream()
                .filter(item -> supportingIds.contains(item.evidenceId()))
                .toList();
        var bothEnds = mentions.stream()
                        .anyMatch(item -> snapshot.source().endpointId().equals(item.endpointId()))
                && mentions.stream()
                        .anyMatch(item -> snapshot.target().endpointId().equals(item.endpointId()));
        if ((!claim && !bothEnds) || (timing.plausibility() != TemporalAssessment.Plausibility.COMPATIBLE && !claim))
            return null;
        var steps = new ArrayList<FinalAdjudication.MechanismStep>();
        for (var step : assessment.mechanismChain()) {
            var grounded = supported.stream()
                    .filter(link -> link.targetKind() == EvidenceLink.TargetKind.MECHANISM_STEP
                            && step.stepRef().equals(link.targetRef()))
                    .map(EvidenceLink::evidenceId)
                    .distinct()
                    .toList();
            if (step.support() != MechanismStep.Support.SUPPORTED || grounded.isEmpty()) return null;
            steps.add(new FinalAdjudication.MechanismStep(
                    step.change(), FinalAdjudication.SupportBasis.CASE_EVIDENCE, grounded));
        }
        if (steps.isEmpty()) return null;
        var orderIds = claim ? List.of(snapshot.proposition().materialFingerprint()) : List.<String>of();
        return new FinalAdjudication(
                CausalModelReviewOutcome.LLM_ACCEPT,
                CausalModelRelationType.valueOf(
                        assessment.recommendedRelationType().name()),
                bothEnds ? FinalAdjudication.EvidenceLevel.SUPPORTED : FinalAdjudication.EvidenceLevel.REPORTED,
                FinalAdjudication.Direction.FORWARD,
                orderIds,
                supportingIds,
                List.of(),
                steps,
                List.of(),
                FinalAdjudication.TemporalAssessment.COMPATIBLE,
                orderIds,
                rationale);
    }
}
