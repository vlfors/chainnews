package dev.vlfors.chainnews.causality.internal.application.analysis;

import dev.vlfors.chainnews.causality.internal.domain.CausalAssessment;

import java.time.Duration;

/** Validated analysis policy; every value that can change a result is part of a fingerprint. */
public record AnalysisSettings(
        String analysisVersion,
        String temporalPolicyVersion,
        String evidenceSelectionPolicyVersion,
        String qualityGateVersion,
        String routingPolicyVersion,
        int standardEvidencePerEvent,
        int premiumEvidencePerEvent,
        int maxEvidencePerGroup,
        int maxMechanismSteps,
        int maxAlternativeCauses,
        int maxTextChars,
        int maxTargetsPerBatch,
        int maxSourcesPerTarget,
        int maxPairsPerBatch,
        int planningWindow,
        int maxUniqueEventsPerBatch,
        int maxEvidencePerBatch,
        long maxEstimatedInputTokens,
        long maxEstimatedOutputTokens,
        Duration onlineMaxBatchWait,
        Duration backfillMaxBatchWait,
        double qualityHighConfidenceThreshold,
        boolean premiumEscalationEnabled,
        boolean escalateInsufficientWithUnusedEvidence,
        boolean publishDegradedStandardOnPremiumFailure,
        boolean crossGroupObservationsEnabled,
        int providerMaxAttempts,
        int pairRedriveAttempts,
        Duration retryBaseDelay,
        Duration lease,
        /* REL-63 (variant A, behind a flag): reuse a pair's earlier analysis while its pair fingerprint is unchanged. */
        boolean pairAnalysisReuseEnabled) {
    /** The same settings with pair-level analysis reuse switched on or off (REL-63). */
    public AnalysisSettings withPairAnalysisReuse(boolean enabled) {
        return new AnalysisSettings(
                analysisVersion,
                temporalPolicyVersion,
                evidenceSelectionPolicyVersion,
                qualityGateVersion,
                routingPolicyVersion,
                standardEvidencePerEvent,
                premiumEvidencePerEvent,
                maxEvidencePerGroup,
                maxMechanismSteps,
                maxAlternativeCauses,
                maxTextChars,
                maxTargetsPerBatch,
                maxSourcesPerTarget,
                maxPairsPerBatch,
                planningWindow,
                maxUniqueEventsPerBatch,
                maxEvidencePerBatch,
                maxEstimatedInputTokens,
                maxEstimatedOutputTokens,
                onlineMaxBatchWait,
                backfillMaxBatchWait,
                qualityHighConfidenceThreshold,
                premiumEscalationEnabled,
                escalateInsufficientWithUnusedEvidence,
                publishDegradedStandardOnPremiumFailure,
                crossGroupObservationsEnabled,
                providerMaxAttempts,
                pairRedriveAttempts,
                retryBaseDelay,
                lease,
                enabled);
    }

    public CausalAssessment.Limits assessmentLimits() {
        return new CausalAssessment.Limits(maxMechanismSteps, maxAlternativeCauses, maxTextChars);
    }

    public int evidencePerEvent(ModelRoute route) {
        return route == ModelRoute.PREMIUM ? premiumEvidencePerEvent : standardEvidencePerEvent;
    }

    /** Settings that change chunk boundaries or evidence selection, hence the group input. */
    public String groupPolicyCanonical() {
        return String.join(
                "|",
                analysisVersion,
                temporalPolicyVersion,
                evidenceSelectionPolicyVersion,
                qualityGateVersion,
                routingPolicyVersion,
                Integer.toString(standardEvidencePerEvent),
                Integer.toString(premiumEvidencePerEvent),
                Integer.toString(maxEvidencePerGroup),
                Integer.toString(maxSourcesPerTarget),
                Integer.toString(maxPairsPerBatch),
                Long.toString(maxEstimatedInputTokens),
                Integer.toString(maxMechanismSteps),
                Integer.toString(maxAlternativeCauses),
                Integer.toString(maxTextChars),
                Double.toString(qualityHighConfidenceThreshold),
                Boolean.toString(premiumEscalationEnabled),
                Boolean.toString(escalateInsufficientWithUnusedEvidence));
    }
}
