package dev.vlfors.chainnews.validation.internal.application.decision;

import dev.vlfors.chainnews.validation.internal.domain.CheckResult;
import dev.vlfors.chainnews.validation.internal.domain.DecisionOutcome;
import dev.vlfors.chainnews.validation.internal.domain.EvidenceDimensions;
import dev.vlfors.chainnews.validation.internal.domain.ReasonCode;
import dev.vlfors.chainnews.validation.internal.domain.RelationEvidenceRef;
import dev.vlfors.chainnews.validation.internal.domain.RelationType;
import dev.vlfors.chainnews.validation.internal.domain.ResolutionStatus;
import dev.vlfors.chainnews.validation.internal.domain.TemporalOutcome;
import dev.vlfors.chainnews.validation.internal.domain.VerificationReport;
import dev.vlfors.chainnews.validation.internal.domain.VerificationReport.AlternativePlausibility;
import dev.vlfors.chainnews.validation.internal.domain.VerificationReport.StepSupport;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * Conservative, ordered decision policy. Rule order is part of the version:
 * contract admissibility first, then REJECT rules, then DEFER rules; ACCEPT only when every strict
 * condition holds. Neither the LLM confidence nor the support score is a gate.
 *
 * <p>When the dates cannot prove the order
 * ({@code TEMPORAL_INDETERMINATE}), a cited explicit, unhedged article claim of exactly
 * {@code source -> target} is an admissible temporal basis. A proven contradiction
 * ({@code TEMPORAL_INCOMPATIBLE}) or a temporal assessment mismatch still blocks.</p>
 */
public final class CausalDecisionPolicy {
    public static final String VERSION = "causal-decision-v5";

    /** WARN codes that do not block automatic acceptance. */
    static final Set<ReasonCode> NON_BLOCKING_WARNINGS = Set.of(ReasonCode.ALTERNATIVE_CAUSE_UNKNOWN);

    public record Verdict(DecisionOutcome outcome, RelationType acceptedRelationType, List<ReasonCode> reasonCodes) {
        public Verdict {
            reasonCodes = reasonCodes.stream().distinct().sorted().toList();
        }
    }

    /** The support score is deliberately not an input: no numeric threshold can create a relation. */
    public Verdict decide(VerificationReport report) {
        return decide(report, null, null);
    }

    public Verdict decide(VerificationReport report, UUID source, UUID target) {
        var facts = report.facts();
        // Rule zero: unsupported contract never reaches temporal, evidence or identity rules.
        if (!facts.contractSupported()) return defer(ReasonCode.ASSESSMENT_CONTRACT_UNSUPPORTED);
        if (!facts.unknownUpstreamCodes().isEmpty()) {
            return defer(ReasonCode.ASSESSMENT_CONTRACT_UNSUPPORTED, ReasonCode.UNKNOWN_UPSTREAM_CODE);
        }

        // REJECT: first applicable rule.
        if (report.temporalOutcome() == TemporalOutcome.TEMPORAL_INCOMPATIBLE) {
            return new Verdict(DecisionOutcome.REJECT, null, List.of(ReasonCode.TEMPORAL_INCOMPATIBLE));
        }
        if (facts.identityViolated()) {
            return new Verdict(DecisionOutcome.REJECT, null, List.of(ReasonCode.IDENTITY_VIOLATION));
        }
        if ("DETERMINISTIC".equals(facts.qualityStatus())) {
            for (var reason : List.of(
                    ReasonCode.NO_PAIR_SPECIFIC_SIGNAL,
                    ReasonCode.UNRESOLVED_ENDPOINT,
                    ReasonCode.SELF_PAIR,
                    ReasonCode.MISSING_GROUNDED_CONTEXT)) {
                if (facts.upstreamReasonCodes().contains(reason.name())) return defer(reason);
            }
            return defer(ReasonCode.UNDETERMINED_REQUIRES_REVIEW);
        }
        if ("PASSED".equals(facts.qualityStatus())
                && "NOT_SUPPORTED".equals(facts.assessmentConclusion())
                && report.evidence().verdict() == CheckResult.Verdict.PASS
                && report.evidenceRefs().stream().anyMatch(CausalDecisionPolicy::directContradiction)) {
            return new Verdict(DecisionOutcome.REJECT, null, List.of(ReasonCode.COUNTER_EVIDENCE_MATERIAL));
        }

        var reasons = new ArrayList<ReasonCode>();
        switch (report.temporalOutcome()) {
            case TEMPORAL_INDETERMINATE -> {
                if (!claimOrder(report)) reasons.add(ReasonCode.TEMPORAL_INDETERMINATE);
            }
            case TEMPORAL_ASSESSMENT_MISMATCH -> reasons.add(ReasonCode.TEMPORAL_ASSESSMENT_MISMATCH);
            default -> {}
        }
        // A late source cannot explain an aggregate target; never auto-accepted.
        if (report.temporal().has(ReasonCode.LATE_SOURCE_FOR_AGGREGATE_TARGET)) {
            reasons.add(ReasonCode.LATE_SOURCE_FOR_AGGREGATE_TARGET);
        }
        reasons.addAll(report.evidence().reasonCodes());
        reasons.addAll(report.consistency().reasonCodes());
        if ("DEGRADED".equals(facts.qualityStatus())) reasons.add(ReasonCode.QUALITY_DEGRADED);
        if ("UNDETERMINED".equals(facts.assessmentConclusion())) reasons.add(ReasonCode.UNDETERMINED_REQUIRES_REVIEW);
        if ("CONTESTED".equals(facts.assessmentConclusion())) reasons.add(ReasonCode.CONTESTED);
        if ("NOT_SUPPORTED".equals(facts.assessmentConclusion())) reasons.add(ReasonCode.UNDETERMINED_REQUIRES_REVIEW);
        if (facts.upstreamReasonCodes().contains("INSUFFICIENT_EVIDENCE")
                || facts.upstreamReasonCodes().contains("IMPLAUSIBLE")) {
            // Luna's IMPLAUSIBLE is lack of support, not a structural contradiction Java can veto.
            reasons.add(ReasonCode.INSUFFICIENT_EVIDENCE);
        }
        if (facts.upstreamReasonCodes().contains("MISSING_GROUNDED_CONTEXT")) {
            reasons.add(ReasonCode.MISSING_GROUNDED_CONTEXT);
        }
        if (facts.recommendedRelationType() == null) reasons.add(ReasonCode.RECOMMENDED_TYPE_MISSING);
        reasons.addAll(report.mechanism().reasonCodes());
        if (facts.steps().stream().anyMatch(step -> step != StepSupport.SUPPORTED)) {
            reasons.add(ReasonCode.MECHANISM_NOT_FULLY_GROUNDED);
        }
        var hasClaim = report.evidenceRefs().stream().anyMatch(RelationEvidenceRef::explicitRelationClaim);
        var groundedEnds = hasClaim || (supportsEvent(report, source) && supportsEvent(report, target));
        if (!groundedEnds) {
            reasons.add(ReasonCode.RELATION_CLAIM_MISSING);
        }
        if (report.alternatives().has(ReasonCode.COUNTER_EVIDENCE_MATERIAL)) {
            reasons.add(ReasonCode.COUNTER_EVIDENCE_MATERIAL);
        }
        if (facts.alternatives().stream().anyMatch(AlternativePlausibility::material)) {
            reasons.add(ReasonCode.ALTERNATIVE_CAUSE_MATERIAL);
        }
        if (!facts.blockingUncertaintyCodes().isEmpty()) reasons.add(ReasonCode.BLOCKING_UNCERTAINTY);
        reasons.removeIf(code -> code == ReasonCode.TEMPORAL_CONFIRMED);
        if (!reasons.isEmpty()) {
            reasons.addAll(report.alternatives().reasonCodes().stream()
                    .filter(code -> code == ReasonCode.COUNTER_EVIDENCE_NOT_FOUND)
                    .toList());
            return new Verdict(DecisionOutcome.DEFER, null, reasons);
        }

        if (strictAccept(report)) {
            var accepted = new ArrayList<>(List.of(
                    ReasonCode.ACCEPTED_CONTRIBUTION_SUPPORTED,
                    claimOrder(report)
                            ? ReasonCode.TEMPORAL_ORDER_FROM_RELATION_CLAIM
                            : ReasonCode.TEMPORAL_CONFIRMED));
            accepted.addAll(report.alternatives().reasonCodes());
            return new Verdict(DecisionOutcome.ACCEPT, facts.recommendedRelationType(), accepted);
        }
        return defer(ReasonCode.UNDETERMINED_REQUIRES_REVIEW);
    }

    /** Dates cannot prove the order, but an explicit unhedged claim of exactly source -> target states it. */
    private static boolean claimOrder(VerificationReport report) {
        return report.temporalOutcome() == TemporalOutcome.TEMPORAL_INDETERMINATE
                && report.facts().explicitClaimOrder();
    }

    /** Every ACCEPT condition of section 8.3, checked explicitly even after the DEFER rules. */
    private static boolean strictAccept(VerificationReport report) {
        var facts = report.facts();
        var claimOrder = claimOrder(report);
        return facts.recommendedRelationType() != null
                && "SUPPORTED".equals(facts.assessmentConclusion())
                && "PASSED".equals(facts.qualityStatus())
                && (report.temporalOutcome() == TemporalOutcome.TEMPORAL_CONFIRMED || claimOrder)
                && !report.evidenceRefs().isEmpty()
                && report.evidenceRefs().stream()
                        .allMatch(ref -> ref.resolutionStatus() == ResolutionStatus.RESOLVED_EXACT)
                && !facts.steps().isEmpty()
                && facts.steps().stream().allMatch(step -> step == StepSupport.SUPPORTED)
                && report.evidenceRefs().stream()
                        .noneMatch(ref -> ref.counter()
                                && ref.resolved()
                                && ref.strength().material())
                && facts.alternatives().stream().noneMatch(AlternativePlausibility::material)
                && facts.blockingUncertaintyCodes().isEmpty()
                && (claimOrder || passOrNonBlocking(report.temporal()))
                && Stream.of(report.evidence(), report.mechanism(), report.alternatives(), report.consistency())
                        .allMatch(CausalDecisionPolicy::passOrNonBlocking);
    }

    private static boolean supportsEvent(VerificationReport report, UUID eventId) {
        return eventId != null
                && report.evidenceRefs().stream()
                        .anyMatch(ref -> eventId.equals(ref.eventId())
                                && ref.supports()
                                && ref.resolutionStatus() == ResolutionStatus.RESOLVED_EXACT);
    }

    private static boolean directContradiction(RelationEvidenceRef ref) {
        return ref.resolutionStatus() == ResolutionStatus.RESOLVED_EXACT
                && ref.strength().material()
                && ref.targetKind() == EvidenceDimensions.TargetKind.RELATION
                && ref.position() == EvidenceDimensions.Position.CONTRADICTS;
    }

    private static boolean passOrNonBlocking(CheckResult check) {
        return check.verdict() == CheckResult.Verdict.PASS
                || (check.verdict() == CheckResult.Verdict.WARN
                        && check.reasonCodes().stream()
                                .allMatch(code -> NON_BLOCKING_WARNINGS.contains(code)
                                        || code == ReasonCode.COUNTER_EVIDENCE_NOT_FOUND
                                        || code == ReasonCode.ALTERNATIVE_CAUSE_LOWER));
    }

    private static Verdict defer(ReasonCode... codes) {
        return new Verdict(DecisionOutcome.DEFER, null, List.of(codes));
    }
}
