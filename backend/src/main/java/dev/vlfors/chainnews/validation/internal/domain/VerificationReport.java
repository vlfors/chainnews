package dev.vlfors.chainnews.validation.internal.domain;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Immutable report of independent checks over one analysis. Free text never drives the decision;
 * {@code facts} carries the structured values the policy and score are computed from.
 */
public record VerificationReport(
        UUID hypothesisId,
        UUID analysisId,
        String verificationPolicyVersion,
        TemporalOutcome temporalOutcome,
        CheckResult temporal,
        CheckResult evidence,
        CheckResult mechanism,
        CheckResult alternatives,
        CheckResult consistency,
        List<RelationEvidenceRef> evidenceRefs,
        Facts facts) {
    public VerificationReport {
        Objects.requireNonNull(hypothesisId, "hypothesisId must not be null");
        Objects.requireNonNull(analysisId, "analysisId must not be null");
        Objects.requireNonNull(verificationPolicyVersion, "verificationPolicyVersion must not be null");
        Objects.requireNonNull(temporalOutcome, "temporalOutcome must not be null");
        Objects.requireNonNull(temporal, "temporal must not be null");
        Objects.requireNonNull(evidence, "evidence must not be null");
        Objects.requireNonNull(mechanism, "mechanism must not be null");
        Objects.requireNonNull(alternatives, "alternatives must not be null");
        Objects.requireNonNull(consistency, "consistency must not be null");
        evidenceRefs = List.copyOf(evidenceRefs);
        Objects.requireNonNull(facts, "facts must not be null");
    }

    /**
     * Structured, verified view of the assessment. {@code contractSupported=false} means rule zero
     * applies; enums of unsupported values are absent.
     */
    public record Facts(
            boolean contractSupported,
            boolean identityViolated,
            String assessmentConclusion,
            RelationType recommendedRelationType,
            List<String> upstreamReasonCodes,
            List<String> unknownUpstreamCodes,
            List<String> blockingUncertaintyCodes,
            String qualityStatus,
            List<StepSupport> steps,
            List<AlternativePlausibility> alternatives,
            boolean explicitClaimOrder) {
        public Facts {
            upstreamReasonCodes = List.copyOf(upstreamReasonCodes);
            unknownUpstreamCodes = List.copyOf(unknownUpstreamCodes);
            blockingUncertaintyCodes = List.copyOf(blockingUncertaintyCodes);
            steps = List.copyOf(steps);
            alternatives = List.copyOf(alternatives);
        }

        /** @deprecated Verification v1 omitted claim order. Pass {@code explicitClaimOrder} in new reports. */
        @Deprecated
        public Facts(
                boolean contractSupported,
                boolean identityViolated,
                String assessmentConclusion,
                RelationType recommendedRelationType,
                List<String> upstreamReasonCodes,
                List<String> unknownUpstreamCodes,
                List<String> blockingUncertaintyCodes,
                String qualityStatus,
                List<StepSupport> steps,
                List<AlternativePlausibility> alternatives) {
            this(
                    contractSupported,
                    identityViolated,
                    assessmentConclusion,
                    recommendedRelationType,
                    upstreamReasonCodes,
                    unknownUpstreamCodes,
                    blockingUncertaintyCodes,
                    qualityStatus,
                    steps,
                    alternatives,
                    false);
        }

        public static Facts unsupported() {
            return new Facts(
                    false, false, null, null, List.of(), List.of(), List.of(), null, List.of(), List.of(), false);
        }
    }

    public enum StepSupport {
        SUPPORTED(1.0),
        PARTIALLY_SUPPORTED(0.5),
        HYPOTHETICAL(0.0),
        CONTESTED(0.0);

        private final double component;

        StepSupport(double component) {
            this.component = component;
        }

        public double component() {
            return component;
        }
    }

    public enum AlternativePlausibility {
        LOWER(0.25),
        UNKNOWN(0.5),
        COMPARABLE(0.75),
        HIGHER(1.0);

        private final double risk;

        AlternativePlausibility(double risk) {
            this.risk = risk;
        }

        public double risk() {
            return risk;
        }

        public boolean material() {
            return this == COMPARABLE || this == HIGHER;
        }
    }
}
