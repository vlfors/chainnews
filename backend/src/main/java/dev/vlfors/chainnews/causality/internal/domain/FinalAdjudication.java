package dev.vlfors.chainnews.causality.internal.domain;

import java.util.List;
import java.util.Objects;

/**
 * REL-69: the self-contained Terra/Sol verdict. Downstream reads these fields.
 * It does not reconstruct the decision from an earlier Luna report.
 */
public record FinalAdjudication(
        CausalModelReviewOutcome outcome,
        CausalModelRelationType relationType,
        EvidenceLevel evidenceLevel,
        Direction direction,
        List<String> directionEvidenceIds,
        List<String> caseEvidenceIds,
        List<String> counterEvidenceIds,
        List<MechanismStep> mechanismSteps,
        List<Alternative> alternatives,
        TemporalAssessment temporalAssessment,
        List<String> temporalEvidenceIds,
        String rationale) {
    public static final int CONTRACT_VERSION = 2;

    public enum EvidenceLevel {
        REPORTED,
        SUPPORTED,
        HYPOTHESIZED
    }

    public enum Direction {
        FORWARD,
        REVERSE,
        COMMON_CAUSE,
        UNRESOLVED
    }

    public enum SupportBasis {
        CASE_EVIDENCE,
        BACKGROUND_KNOWLEDGE,
        UNKNOWN
    }

    public enum Plausibility {
        LOWER,
        MATERIAL,
        UNKNOWN
    }

    public enum TemporalAssessment {
        COMPATIBLE,
        IMPOSSIBLE,
        UNRESOLVED
    }

    public record MechanismStep(String description, SupportBasis supportBasis, List<String> evidenceIds) {
        public MechanismStep {
            description = required(description, "mechanism description");
            Objects.requireNonNull(supportBasis, "supportBasis must not be null");
            evidenceIds = clean(evidenceIds, "mechanism evidenceIds");
        }
    }

    public record Alternative(String description, Plausibility plausibility, List<String> evidenceIds) {
        public Alternative {
            description = required(description, "alternative description");
            Objects.requireNonNull(plausibility, "plausibility must not be null");
            evidenceIds = clean(evidenceIds, "alternative evidenceIds");
        }
    }

    public FinalAdjudication {
        Objects.requireNonNull(outcome, "outcome must not be null");
        Objects.requireNonNull(evidenceLevel, "evidenceLevel must not be null");
        Objects.requireNonNull(direction, "direction must not be null");
        Objects.requireNonNull(temporalAssessment, "temporalAssessment must not be null");
        if (outcome == CausalModelReviewOutcome.TECHNICAL_BLOCKED) {
            throw new IllegalArgumentException("the model cannot return a technical block");
        }
        if ((outcome == CausalModelReviewOutcome.LLM_ACCEPT) != (relationType != null)) {
            throw new IllegalArgumentException("only an accepted review has a relation type");
        }
        directionEvidenceIds = clean(directionEvidenceIds, "directionEvidenceIds");
        caseEvidenceIds = clean(caseEvidenceIds, "caseEvidenceIds");
        counterEvidenceIds = clean(counterEvidenceIds, "counterEvidenceIds");
        temporalEvidenceIds = clean(temporalEvidenceIds, "temporalEvidenceIds");
        mechanismSteps = List.copyOf(Objects.requireNonNull(mechanismSteps, "mechanismSteps must not be null"));
        alternatives = List.copyOf(Objects.requireNonNull(alternatives, "alternatives must not be null"));
        rationale = required(rationale, "rationale");
        if (rationale.length() > 400) throw new IllegalArgumentException("rationale exceeds 400 characters");
        if (outcome == CausalModelReviewOutcome.LLM_ACCEPT
                && (direction != Direction.FORWARD
                        || (evidenceLevel != EvidenceLevel.REPORTED && evidenceLevel != EvidenceLevel.SUPPORTED))) {
            throw new IllegalArgumentException("an acceptance states FORWARD and REPORTED or SUPPORTED");
        }
        if (evidenceLevel == EvidenceLevel.HYPOTHESIZED && outcome == CausalModelReviewOutcome.LLM_ACCEPT) {
            throw new IllegalArgumentException("HYPOTHESIZED is not an acceptance");
        }
    }

    /** Background knowledge alone is HYPOTHESIZED. Case evidence leaves the level to the reviewer. */
    public EvidenceLevel levelSupportedByCaseEvidence() {
        var caseStep = mechanismSteps.stream().anyMatch(step -> step.supportBasis() == SupportBasis.CASE_EVIDENCE);
        if (caseEvidenceIds.isEmpty() || !caseStep) return EvidenceLevel.HYPOTHESIZED;
        return evidenceLevel;
    }

    public String canonical() {
        return String.join(
                "|",
                "final-adjudication-v2",
                outcome.name(),
                relationType == null ? "" : relationType.name(),
                evidenceLevel.name(),
                direction.name(),
                String.join(",", directionEvidenceIds),
                String.join(",", caseEvidenceIds),
                String.join(",", counterEvidenceIds),
                temporalAssessment.name(),
                String.join(",", temporalEvidenceIds),
                rationale);
    }

    private static List<String> clean(List<String> values, String name) {
        Objects.requireNonNull(values, name + " must not be null");
        if (values.stream().anyMatch(value -> value == null || value.isBlank())) {
            throw new IllegalArgumentException(name + " must contain non-blank values");
        }
        return values.stream().map(String::strip).distinct().sorted().toList();
    }

    private static String required(String value, String name) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(name + " must not be blank");
        return value.strip();
    }
}
