package dev.vlfors.chainnews.causality.internal.adapter.configuration;

import dev.vlfors.chainnews.causality.internal.adapter.llm.CausalPromptResources;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

@ConfigurationProperties("chainnews.causality")
public record CausalityProperties(
        Boolean enabled,
        String analysisVersion,
        String temporalPolicyVersion,
        String promptVersion,
        String schemaVersion,
        Integer standardMaxEvidenceItemsPerEvent,
        Integer premiumMaxEvidenceItemsPerEvent,
        Integer maxEvidenceItemsPerTargetGroup,
        Integer maxMechanismSteps,
        Integer maxAlternativeCauses,
        Integer maxRationaleChars,
        Integer maxTargetsPerBatch,
        Integer maxSourcesPerTarget,
        Integer maxPairsPerBatch,
        Integer batchPlanningWindow,
        Integer maxUniqueEventsPerBatch,
        Integer maxEvidenceItemsPerBatch,
        Long maxEstimatedInputTokens,
        Long maxEstimatedOutputTokens,
        Long reservedOutputTokensPerPair,
        Long providerContextWindowTokens,
        Long providerMaxOutputTokens,
        Double tokenSafetyMargin,
        Duration onlineMaxBatchWait,
        Duration backfillMaxBatchWait,
        String tokenEstimatorVersion,
        String evidenceSelectionPolicyVersion,
        String qualityGateVersion,
        String routingPolicyVersion,
        Double qualityHighConfidenceThreshold,
        String provider,
        String standardModelRoute,
        String premiumModelRoute,
        String terraModelRoute,
        String solModelRoute,
        Double terraInputCostPerMillionUsd,
        Double terraOutputCostPerMillionUsd,
        Double solInputCostPerMillionUsd,
        Double solOutputCostPerMillionUsd,
        Double adjudicationDailyBudgetUsd,
        Boolean adjudicationEnabled,
        Boolean adjudicationShadowMode,
        Boolean adjudicationProductionEdgesEnabled,
        Boolean premiumEscalationEnabled,
        Integer premiumEscalationAttempts,
        Boolean escalateInsufficientWithUnusedEvidence,
        Boolean publishDegradedStandardOnPremiumFailure,
        Boolean crossGroupObservationsEnabled,
        Integer providerMaxAttempts,
        Integer repairAttempts,
        Integer pairRedriveAttempts,
        Duration analysisCallTimeout,
        Duration reviewCallTimeout,
        Duration retryBaseDelay,
        Duration reviewRetryBaseDelay,
        Duration reviewRetryMaxDelay,
        Duration lease,
        Duration workerDelay,
        Duration technicalPayloadRetention,
        Duration attemptMetadataRetention,
        Double lunaInputCostPerMillionUsd,
        Double lunaOutputCostPerMillionUsd,
        Double analysisDailyBudgetUsd,
        Duration groupQuietPeriod,
        Duration groupMaxWait,
        Boolean pairAnalysisReuseEnabled,
        Integer reviewRecallAuditPercent,
        Integer reviewTerraMaxInflight,
        Integer reviewSolMaxInflight) {
    public CausalityProperties {
        enabled = enabled == null || enabled;
        analysisVersion = text(analysisVersion, "causal-analysis-v2");
        temporalPolicyVersion = text(temporalPolicyVersion, "causal-temporal-v1");
        promptVersion = text(promptVersion, CausalPromptResources.PROMPT_VERSION);
        schemaVersion = text(schemaVersion, "causal-schema-v2");
        standardMaxEvidenceItemsPerEvent = value(standardMaxEvidenceItemsPerEvent, 4);
        premiumMaxEvidenceItemsPerEvent = value(premiumMaxEvidenceItemsPerEvent, 8);
        maxEvidenceItemsPerTargetGroup = value(maxEvidenceItemsPerTargetGroup, 168);
        maxMechanismSteps = value(maxMechanismSteps, 6);
        maxAlternativeCauses = value(maxAlternativeCauses, 3);
        maxRationaleChars = value(maxRationaleChars, 400);
        maxTargetsPerBatch = value(maxTargetsPerBatch, 3);
        maxSourcesPerTarget = value(maxSourcesPerTarget, 20);
        maxPairsPerBatch = value(maxPairsPerBatch, 6);
        batchPlanningWindow = value(batchPlanningWindow, 32);
        maxUniqueEventsPerBatch = value(maxUniqueEventsPerBatch, 64);
        maxEvidenceItemsPerBatch = value(maxEvidenceItemsPerBatch, 252);
        maxEstimatedInputTokens = value(maxEstimatedInputTokens, 70_000L);
        maxEstimatedOutputTokens = value(maxEstimatedOutputTokens, 48_000L);
        reservedOutputTokensPerPair = value(reservedOutputTokensPerPair, 700L);
        providerContextWindowTokens = value(providerContextWindowTokens, 128_000L);
        providerMaxOutputTokens = value(providerMaxOutputTokens, 64_000L);
        tokenSafetyMargin = tokenSafetyMargin == null ? 0.15 : tokenSafetyMargin;
        onlineMaxBatchWait = onlineMaxBatchWait == null ? Duration.ofMillis(500) : onlineMaxBatchWait;
        backfillMaxBatchWait = backfillMaxBatchWait == null ? Duration.ofSeconds(5) : backfillMaxBatchWait;
        tokenEstimatorVersion = text(tokenEstimatorVersion, "causal-token-estimator-v1");
        evidenceSelectionPolicyVersion = text(evidenceSelectionPolicyVersion, "causal-evidence-selection-v1");
        qualityGateVersion = text(qualityGateVersion, "causal-quality-gate-v1");
        routingPolicyVersion = text(routingPolicyVersion, "causal-routing-v1");
        qualityHighConfidenceThreshold = qualityHighConfidenceThreshold == null ? 0.80 : qualityHighConfidenceThreshold;
        provider = text(provider, "configured-chat-model");
        standardModelRoute = standardModelRoute == null ? "" : standardModelRoute.strip();
        premiumModelRoute = premiumModelRoute == null ? "" : premiumModelRoute.strip();
        terraModelRoute = terraModelRoute == null ? "" : terraModelRoute.strip();
        solModelRoute = solModelRoute == null ? "" : solModelRoute.strip();
        terraInputCostPerMillionUsd = cost(terraInputCostPerMillionUsd);
        terraOutputCostPerMillionUsd = cost(terraOutputCostPerMillionUsd);
        solInputCostPerMillionUsd = cost(solInputCostPerMillionUsd);
        solOutputCostPerMillionUsd = cost(solOutputCostPerMillionUsd);
        lunaInputCostPerMillionUsd = cost(lunaInputCostPerMillionUsd);
        lunaOutputCostPerMillionUsd = cost(lunaOutputCostPerMillionUsd);
        if (analysisDailyBudgetUsd != null
                && (!Double.isFinite(analysisDailyBudgetUsd) || analysisDailyBudgetUsd <= 0)) {
            throw new IllegalArgumentException("analysis daily budget must be positive when set");
        }
        if (adjudicationDailyBudgetUsd != null
                && (!Double.isFinite(adjudicationDailyBudgetUsd) || adjudicationDailyBudgetUsd <= 0)) {
            throw new IllegalArgumentException("adjudication daily budget must be positive when set");
        }
        adjudicationEnabled = adjudicationEnabled != null && adjudicationEnabled;
        adjudicationShadowMode = adjudicationShadowMode == null || adjudicationShadowMode;
        adjudicationProductionEdgesEnabled =
                adjudicationProductionEdgesEnabled != null && adjudicationProductionEdgesEnabled;
        premiumEscalationEnabled = premiumEscalationEnabled == null || premiumEscalationEnabled;
        premiumEscalationAttempts = value(premiumEscalationAttempts, 1);
        escalateInsufficientWithUnusedEvidence =
                escalateInsufficientWithUnusedEvidence != null && escalateInsufficientWithUnusedEvidence;
        publishDegradedStandardOnPremiumFailure =
                publishDegradedStandardOnPremiumFailure == null || publishDegradedStandardOnPremiumFailure;
        crossGroupObservationsEnabled = crossGroupObservationsEnabled != null && crossGroupObservationsEnabled;
        providerMaxAttempts = value(providerMaxAttempts, 3);
        repairAttempts = repairAttempts == null ? 1 : repairAttempts;
        pairRedriveAttempts = pairRedriveAttempts == null ? 2 : pairRedriveAttempts;
        analysisCallTimeout = analysisCallTimeout == null ? Duration.ofSeconds(90) : analysisCallTimeout;
        // Terra may traverse three ordered routes, each with its own transport timeout.
        reviewCallTimeout = reviewCallTimeout == null ? Duration.ofMinutes(4) : reviewCallTimeout;
        retryBaseDelay = retryBaseDelay == null ? Duration.ofSeconds(10) : retryBaseDelay;
        // REL-60: an online target group is analysed once it has been quiet this long, but never later than
        // group-max-wait after its first unanalysed change. Zero quiet period disables the debounce.
        // REL-63 variant A: off by default — old pairs are then not re-compared with new alternatives.
        pairAnalysisReuseEnabled = pairAnalysisReuseEnabled != null && pairAnalysisReuseEnabled;
        reviewRecallAuditPercent = value(reviewRecallAuditPercent, 0);
        if (reviewRecallAuditPercent < 0 || reviewRecallAuditPercent > 100) {
            throw new IllegalArgumentException("review recall audit percent must be within 0..100");
        }
        reviewTerraMaxInflight = value(reviewTerraMaxInflight, 4);
        reviewSolMaxInflight = value(reviewSolMaxInflight, 1);
        if (reviewTerraMaxInflight <= 0 || reviewSolMaxInflight <= 0) {
            throw new IllegalArgumentException("review inflight limits must be positive");
        }
        groupQuietPeriod = groupQuietPeriod == null ? Duration.ofMinutes(5) : groupQuietPeriod;
        groupMaxWait = groupMaxWait == null ? Duration.ofMinutes(30) : groupMaxWait;
        require(
                !groupQuietPeriod.isNegative()
                        && !groupMaxWait.isNegative()
                        && groupMaxWait.compareTo(groupQuietPeriod) >= 0,
                "group-max-wait must be at least group-quiet-period, both non-negative");
        reviewRetryBaseDelay = reviewRetryBaseDelay == null ? Duration.ofMinutes(1) : reviewRetryBaseDelay;
        reviewRetryMaxDelay = reviewRetryMaxDelay == null ? Duration.ofHours(1) : reviewRetryMaxDelay;
        lease = lease == null ? Duration.ofMinutes(10) : lease;
        workerDelay = workerDelay == null ? Duration.ofSeconds(1) : workerDelay;
        technicalPayloadRetention = technicalPayloadRetention == null ? Duration.ofDays(14) : technicalPayloadRetention;
        attemptMetadataRetention = attemptMetadataRetention == null ? Duration.ofDays(90) : attemptMetadataRetention;
    }

    /** Startup validation, including the joint-deployment rules against Candidate Search {@code top-k}. */
    public void validate(int candidatesTopK) {
        require(
                standardMaxEvidenceItemsPerEvent > 0
                        && premiumMaxEvidenceItemsPerEvent >= standardMaxEvidenceItemsPerEvent,
                "evidence tiers must be positive and premium must not be smaller than standard");
        require(
                maxMechanismSteps > 0 && maxMechanismSteps <= 6,
                "max-mechanism-steps must be within the v1 schema bound");
        require(
                maxAlternativeCauses >= 0 && maxAlternativeCauses <= 3,
                "max-alternative-causes exceeds the v1 schema bound");
        require(maxRationaleChars > 0 && maxRationaleChars <= 400, "max-rationale-chars exceeds the v1 schema bound");
        require(
                maxTargetsPerBatch > 0 && maxSourcesPerTarget > 0 && maxPairsPerBatch > 0 && batchPlanningWindow > 0,
                "batch cardinality limits must be positive");
        require(
                maxTargetsPerBatch <= 16 && maxPairsPerBatch <= 64 * maxTargetsPerBatch,
                "batch cardinality exceeds the v1 schema bounds");
        require(tokenSafetyMargin >= 0 && tokenSafetyMargin < 1, "token-safety-margin must be within [0,1)");
        require(
                reservedOutputTokensPerPair > 0 && reservedOutputTokensPerPair <= maxEstimatedOutputTokens,
                "output reserve must fit at least one pair");
        require(
                maxEstimatedInputTokens + maxEstimatedOutputTokens <= providerContextWindowTokens,
                "estimated input plus output must fit the provider context window");
        require(
                providerMaxOutputTokens >= maxEstimatedOutputTokens,
                "configured model routes must support max-estimated-output-tokens");
        require(
                qualityHighConfidenceThreshold >= 0 && qualityHighConfidenceThreshold <= 1,
                "quality-high-confidence-threshold must be within [0,1]");
        require(premiumEscalationAttempts <= 1, "premium escalation is bounded to one attempt");
        require(
                providerMaxAttempts > 0 && repairAttempts >= 0 && repairAttempts <= 1 && pairRedriveAttempts >= 0,
                "invalid retry, repair or re-drive limits");
        require(
                !analysisCallTimeout.isNegative()
                        && !analysisCallTimeout.isZero()
                        && !reviewCallTimeout.isNegative()
                        && !reviewCallTimeout.isZero()
                        && analysisCallTimeout.compareTo(lease) < 0
                        && reviewCallTimeout.compareTo(lease) < 0,
                "provider call timeouts must be positive and shorter than the work lease");
        require(
                !reviewRetryBaseDelay.isNegative()
                        && !reviewRetryBaseDelay.isZero()
                        && reviewRetryMaxDelay.compareTo(reviewRetryBaseDelay) >= 0,
                "invalid model-review retry cooldown");
        require(
                onlineMaxBatchWait.compareTo(Duration.ofMillis(500)) <= 0 && !onlineMaxBatchWait.isNegative(),
                "online-max-batch-wait must not exceed 500 ms");
        require(
                !backfillMaxBatchWait.isNegative() && lease.compareTo(Duration.ofMinutes(1)) >= 0,
                "invalid wait or lease configuration");
        require(
                promptVersion.equals(CausalPromptResources.PROMPT_VERSION) && schemaVersion.equals("causal-schema-v2"),
                "configured prompt/schema versions are not supported by the loaded resources");
        require(maxSourcesPerTarget >= candidatesTopK, "max-sources-per-target must be >= candidates.top-k");
        // Full target groups are split into deterministic chunks. Retrieval breadth must not force every
        // candidate into one provider call, otherwise a timeout cannot be retried with a smaller payload.
        require(
                (long) standardMaxEvidenceItemsPerEvent * (candidatesTopK + 1) <= maxEvidenceItemsPerTargetGroup,
                "standard evidence of a full group must fit max-evidence-items-per-target-group");
        require(
                maxUniqueEventsPerBatch >= (long) maxTargetsPerBatch * (candidatesTopK + 1),
                "max-unique-events-per-batch must fit max-targets-per-batch full groups");
        require(
                maxEvidenceItemsPerBatch
                        >= (long) maxTargetsPerBatch * standardMaxEvidenceItemsPerEvent * (candidatesTopK + 1),
                "max-evidence-items-per-batch must fit max-targets-per-batch full groups");
        require(
                (long) maxPairsPerBatch * reservedOutputTokensPerPair <= maxEstimatedOutputTokens,
                "output reserve of a full batch must fit max-estimated-output-tokens");
        if (adjudicationEnabled) {
            require(
                    !terraModelRoute.isBlank() && !solModelRoute.isBlank(),
                    "enabled model adjudication requires explicit Terra and Sol model routes");
        }
        require(
                adjudicationShadowMode || (adjudicationEnabled && adjudicationProductionEdgesEnabled),
                "disabling adjudication shadow mode requires the explicit production-edges gate");
        require(
                !adjudicationProductionEdgesEnabled || (adjudicationEnabled && !adjudicationShadowMode),
                "production edges require enabled adjudication with shadow mode disabled");
        if (adjudicationDailyBudgetUsd != null) {
            require(
                    terraInputCostPerMillionUsd > 0
                            && terraOutputCostPerMillionUsd > 0
                            && solInputCostPerMillionUsd > 0
                            && solOutputCostPerMillionUsd > 0,
                    "an adjudication daily budget needs non-zero Terra and Sol token cost rates to measure spend");
        }
        if (analysisDailyBudgetUsd != null) {
            require(
                    lunaInputCostPerMillionUsd > 0 && lunaOutputCostPerMillionUsd > 0,
                    "an analysis daily budget needs non-zero Luna token cost rates to measure spend");
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalStateException("invalid causality configuration: " + message);
    }

    private static String text(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value.strip();
    }

    private static <T> T value(T value, T fallback) {
        return value == null ? fallback : value;
    }

    private static double cost(Double value) {
        if (value == null) return 0.0;
        if (!Double.isFinite(value) || value < 0) {
            throw new IllegalArgumentException("model token cost must be finite and non-negative");
        }
        return value;
    }
}
