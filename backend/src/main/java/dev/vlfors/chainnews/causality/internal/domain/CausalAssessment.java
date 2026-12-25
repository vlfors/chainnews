package dev.vlfors.chainnews.causality.internal.domain;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Untrusted, validated assessment v2 of one directed pair. The recommended relation type, the
 * conclusion and every evidence dimension are separate fields. {@code confidence} is the model's
 * self-assessment kept for audit; it is not a probability or acceptance threshold.
 */
public record CausalAssessment(
        RelationType recommendedRelationType,
        Conclusion conclusion,
        List<String> reasonCodes,
        double confidence,
        List<MechanismStep> mechanismChain,
        List<EvidenceLink> evidenceLinks,
        List<AlternativeCause> alternativeCauses,
        List<String> assumptions,
        List<String> uncertaintyCodes,
        List<String> uncertainties,
        String rationale) {
    public enum RelationType {
        CAUSES,
        CONTRIBUTES_TO
    }

    public enum Conclusion {
        SUPPORTED,
        NOT_SUPPORTED,
        UNDETERMINED,
        CONTESTED
    }

    /** Closed machine-readable vocabularies of assessment semantics v2. */
    public static final Set<String> REASON_CODES = Set.of(
            "TEMPORAL_INCOMPATIBLE",
            "IMPLAUSIBLE",
            "INSUFFICIENT_EVIDENCE",
            "MISSING_GROUNDED_CONTEXT",
            "EVIDENCE_CONFLICT",
            "MECHANISM_GROUNDED",
            "NO_PAIR_SPECIFIC_SIGNAL",
            "UNRESOLVED_ENDPOINT",
            "SELF_PAIR");

    public static final Set<String> UNCERTAINTY_CODES = Set.of(
            "NO_COUNTER_EVIDENCE_PROVIDED",
            "COARSE_TIME",
            "SINGLE_PUBLISHER",
            "CONFOUNDER_POSSIBLE",
            "ENTITY_AMBIGUOUS",
            "EVIDENCE_CONFLICT",
            "MECHANISM_SPECULATIVE");

    public CausalAssessment {
        Objects.requireNonNull(conclusion, "conclusion must not be null");
        reasonCodes = List.copyOf(reasonCodes);
        mechanismChain = List.copyOf(mechanismChain);
        evidenceLinks = List.copyOf(evidenceLinks);
        alternativeCauses = List.copyOf(alternativeCauses);
        assumptions = List.copyOf(assumptions);
        uncertaintyCodes = List.copyOf(uncertaintyCodes);
        uncertainties = List.copyOf(uncertainties);
        Objects.requireNonNull(rationale, "rationale must not be null");
    }

    /** Deterministic assessment for a pair without grounded evidence; never produced by a model. */
    public static CausalAssessment missingGroundedContext() {
        return new CausalAssessment(
                null,
                Conclusion.UNDETERMINED,
                List.of("MISSING_GROUNDED_CONTEXT"),
                0.0,
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                "No grounded evidence is available for this pair.");
    }

    public static CausalAssessment admissionDeferred(String reason) {
        return new CausalAssessment(
                null,
                Conclusion.UNDETERMINED,
                List.of(reason),
                0.0,
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                "Pair deferred before model analysis: " + reason);
    }

    /** Deterministic assessment of a provably impossible temporal order; never produced by a model. */
    public static CausalAssessment temporalIncompatible() {
        return new CausalAssessment(
                null,
                Conclusion.NOT_SUPPORTED,
                List.of("TEMPORAL_INCOMPATIBLE"),
                0.0,
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                "The source provably started after every possible start of the target.");
    }

    public List<EvidenceLink> supporting() {
        return evidenceLinks.stream()
                .filter(link -> link.position() == EvidenceLink.Position.SUPPORTS)
                .toList();
    }

    public List<EvidenceLink> counter() {
        return evidenceLinks.stream().filter(EvidenceLink::counter).toList();
    }

    /** Semantic rule violations as bounded, safe codes; empty means the assessment is valid. */
    public List<String> violations(Set<String> knownEvidenceIds, Limits limits) {
        var codes = new ArrayList<String>();
        if (!Double.isFinite(confidence) || confidence < 0 || confidence > 1) codes.add("CONFIDENCE_RANGE");
        if (rationale.isBlank() || rationale.length() > limits.maxTextChars()) codes.add("RATIONALE_BOUNDS");
        if (mechanismChain.size() > limits.maxMechanismSteps()) codes.add("MECHANISM_TOO_LONG");
        if (alternativeCauses.size() > limits.maxAlternativeCauses()) codes.add("TOO_MANY_ALTERNATIVES");
        if (conclusion == Conclusion.SUPPORTED && mechanismChain.isEmpty()) codes.add("SUPPORTED_WITHOUT_MECHANISM");
        if (conclusion == Conclusion.SUPPORTED && recommendedRelationType == null) codes.add("SUPPORTED_WITHOUT_TYPE");
        if (conclusion == Conclusion.NOT_SUPPORTED && recommendedRelationType != null)
            codes.add("TYPE_WITHOUT_SUPPORT");
        if (conclusion == Conclusion.NOT_SUPPORTED && reasonCodes.isEmpty()) codes.add("NOT_SUPPORTED_WITHOUT_REASON");
        if (!REASON_CODES.containsAll(reasonCodes)) codes.add("UNKNOWN_REASON_CODE");
        if (!UNCERTAINTY_CODES.containsAll(uncertaintyCodes)) codes.add("UNKNOWN_UNCERTAINTY_CODE");
        if (!mechanismChain.isEmpty()) codes.addAll(chainViolations());
        var referenced = new ArrayList<String>();
        mechanismChain.forEach(step -> referenced.addAll(step.evidenceIds()));
        evidenceLinks.forEach(link -> referenced.add(link.evidenceId()));
        alternativeCauses.forEach(it -> referenced.addAll(it.evidenceIds()));
        if (!knownEvidenceIds.containsAll(referenced)) codes.add("UNKNOWN_EVIDENCE");
        if (evidenceLinks.stream().map(EvidenceLink::key).distinct().count() != evidenceLinks.size()) {
            codes.add("DUPLICATE_EVIDENCE");
        }
        var stepRefs = mechanismChain.stream().map(MechanismStep::stepRef).collect(Collectors.toSet());
        if (evidenceLinks.stream().anyMatch(link -> !targetValid(link, stepRefs))) codes.add("LINK_TARGET_INVALID");
        if (mechanismChain.stream()
                .anyMatch(step -> !Set.copyOf(step.evidenceIds()).equals(stepEvidence(step)))) {
            codes.add("MECHANISM_EVIDENCE_MISMATCH");
        }
        if (evidenceLinks.stream().anyMatch(it -> blankOrLong(it.rationale(), limits))
                || alternativeCauses.stream().anyMatch(it -> blankOrLong(it.description(), limits))
                || mechanismChain.stream().anyMatch(it -> blankOrLong(it.change(), limits))
                || uncertainties.stream().anyMatch(it -> blankOrLong(it, limits))
                || assumptions.stream().anyMatch(it -> blankOrLong(it, limits))) {
            codes.add("TEXT_BOUNDS");
        }
        return codes.stream().distinct().sorted().toList();
    }

    /** Evidence ids bound to a step by the authoritative typed links. */
    public Set<String> stepEvidence(MechanismStep step) {
        return evidenceLinks.stream()
                .filter(link -> link.targetKind() == EvidenceLink.TargetKind.MECHANISM_STEP
                        && link.targetRef().equals(step.stepRef()))
                .map(EvidenceLink::evidenceId)
                .collect(Collectors.toSet());
    }

    private static boolean targetValid(EvidenceLink link, Set<String> stepRefs) {
        return switch (link.targetKind()) {
            case RELATION -> link.targetRef().equals(EvidenceLink.RELATION_REF);
            case MECHANISM_STEP -> stepRefs.contains(link.targetRef());
            case EVENT ->
                link.targetRef().equals(MechanismStep.SOURCE)
                        || link.targetRef().equals(MechanismStep.TARGET);
        };
    }

    private List<String> chainViolations() {
        var codes = new ArrayList<String>();
        var nodes = new HashSet<String>();
        for (int i = 0; i < mechanismChain.size(); i++) {
            var step = mechanismChain.get(i);
            if (step.sequence() != i + 1) codes.add("MECHANISM_SEQUENCE");
            if (step.causeRef().equals(step.effectRef())) codes.add("MECHANISM_CYCLE");
            if (i == 0 && !step.causeRef().equals(MechanismStep.SOURCE)) codes.add("MECHANISM_START");
            if (i == mechanismChain.size() - 1 && !step.effectRef().equals(MechanismStep.TARGET)) {
                codes.add("MECHANISM_END");
            }
            if (i > 0 && !mechanismChain.get(i - 1).effectRef().equals(step.causeRef())) codes.add("MECHANISM_BROKEN");
            if (i < mechanismChain.size() - 1) {
                var node = step.effectRef();
                if (node.equals(MechanismStep.SOURCE) || node.equals(MechanismStep.TARGET) || !nodes.add(node)) {
                    codes.add("MECHANISM_CYCLE");
                }
            }
        }
        return codes;
    }

    private static boolean blankOrLong(String text, Limits limits) {
        return text == null || text.isBlank() || text.length() > limits.maxTextChars();
    }

    /** Copy with every evidence reference translated, e.g. from batch-local refs to canonical ids. */
    public CausalAssessment mapEvidence(Function<String, String> mapping) {
        return new CausalAssessment(
                recommendedRelationType,
                conclusion,
                reasonCodes,
                confidence,
                mechanismChain.stream()
                        .map(step -> new MechanismStep(
                                step.sequence(),
                                step.causeRef(),
                                step.effectRef(),
                                step.change(),
                                step.evidenceIds().stream().map(mapping).toList(),
                                step.support(),
                                step.uncertainties()))
                        .toList(),
                evidenceLinks.stream()
                        .map(link -> link.withEvidenceId(mapping.apply(link.evidenceId())))
                        .toList(),
                alternativeCauses.stream()
                        .map(it -> new AlternativeCause(
                                it.description(),
                                it.evidenceIds().stream().map(mapping).toList(),
                                it.relativePlausibility()))
                        .toList(),
                assumptions,
                uncertaintyCodes,
                uncertainties,
                rationale);
    }

    public record Limits(int maxMechanismSteps, int maxAlternativeCauses, int maxTextChars) {}
}
