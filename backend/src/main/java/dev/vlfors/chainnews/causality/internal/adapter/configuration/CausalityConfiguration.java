package dev.vlfors.chainnews.causality.internal.adapter.configuration;

import dev.vlfors.chainnews.BenchmarkDispatchFence;
import dev.vlfors.chainnews.causality.internal.adapter.llm.CausalPromptResources;
import dev.vlfors.chainnews.causality.internal.adapter.llm.LlmCausalRelationAnalyzer;
import dev.vlfors.chainnews.causality.internal.adapter.persistence.JacksonVerificationReportMaterializer;
import dev.vlfors.chainnews.causality.internal.application.analysis.AnalysisSettings;
import dev.vlfors.chainnews.causality.internal.application.analysis.AnalyzeCausalBatch;
import dev.vlfors.chainnews.causality.internal.application.analysis.BatchAssembler;
import dev.vlfors.chainnews.causality.internal.application.analysis.CharacterTokenEstimator;
import dev.vlfors.chainnews.causality.internal.application.analysis.GroupPlanner;
import dev.vlfors.chainnews.causality.internal.application.analysis.RegisterCandidateInput;
import dev.vlfors.chainnews.causality.internal.application.analysis.RegisterModelReviewRequest;
import dev.vlfors.chainnews.causality.internal.application.analysis.AnalysisSpendLimit;
import dev.vlfors.chainnews.causality.internal.application.analysis.ModelReviewSpendLimit;
import dev.vlfors.chainnews.causality.internal.application.port.CausalAnalysisSpendReader;
import dev.vlfors.chainnews.causality.internal.application.analysis.ProcessModelReview;
import dev.vlfors.chainnews.causality.internal.application.analysis.HydrateOpenCandidate;
import dev.vlfors.chainnews.causality.internal.application.analysis.ProcessOpenHypothesisWork;
import dev.vlfors.chainnews.causality.internal.application.analysis.ProcessOpenModelReview;
import dev.vlfors.chainnews.causality.internal.application.analysis.RedriveFailedCausalGroups;
import dev.vlfors.chainnews.causality.internal.application.port.CausalModelReviewCallStore;
import dev.vlfors.chainnews.causality.internal.application.port.AnalysisTokenEstimator;
import dev.vlfors.chainnews.causality.internal.application.port.AnalysisBatchCapacity;
import dev.vlfors.chainnews.causality.internal.application.port.CausalAnalysisContextProvider;
import dev.vlfors.chainnews.causality.internal.application.port.CausalAnalysisStore;
import dev.vlfors.chainnews.causality.internal.application.port.CausalAssessmentPublisher;
import dev.vlfors.chainnews.causality.internal.application.port.CausalModelReviewRequestStore;
import dev.vlfors.chainnews.causality.internal.application.port.CausalModelReviewStore;
import dev.vlfors.chainnews.causality.internal.application.port.CausalModelReviewWorkStore;
import dev.vlfors.chainnews.causality.internal.application.port.CausalModelReviewPublisher;
import dev.vlfors.chainnews.causality.internal.application.port.CausalModelAdjudicator;
import dev.vlfors.chainnews.causality.analysisresults.CausalAnalysisResultReader;
import dev.vlfors.chainnews.causality.internal.application.port.CausalityClock;
import dev.vlfors.chainnews.causality.internal.application.port.CausalityTelemetry;
import dev.vlfors.chainnews.causality.internal.application.port.CausalityTransactions;
import dev.vlfors.chainnews.causality.internal.application.port.OpenCandidateHydrationStore;
import dev.vlfors.chainnews.causality.internal.application.port.OpenHypothesisSnapshotFactory;
import dev.vlfors.chainnews.causality.internal.application.port.OpenHypothesisWorkStore;
import dev.vlfors.chainnews.causality.internal.application.port.OpenModelAdjudicator;
import dev.vlfors.chainnews.causality.internal.application.port.OpenModelReviewWorkStore;
import dev.vlfors.chainnews.causality.internal.application.port.PaidWorkWindow;
import dev.vlfors.chainnews.causality.analysisresults.CausalHypothesisLedger;
import dev.vlfors.chainnews.causality.internal.application.temporal.TemporalRelationAnalyzer;
import dev.vlfors.chainnews.llmbudget.admission.PaidCallGate;
import dev.vlfors.chainnews.llmbudget.admission.PaidRunControl;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.Map;
import java.util.function.Supplier;
import java.util.stream.Collectors;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(CausalityProperties.class)
class CausalityConfiguration {
    @Bean
    AnalysisSettings causalAnalysisSettings(
            CausalityProperties p, @Value("${chainnews.candidates.top-k:20}") int candidatesTopK) {
        p.validate(candidatesTopK);
        return new AnalysisSettings(
                p.analysisVersion(),
                p.temporalPolicyVersion(),
                p.evidenceSelectionPolicyVersion(),
                p.qualityGateVersion(),
                p.routingPolicyVersion(),
                p.standardMaxEvidenceItemsPerEvent(),
                p.premiumMaxEvidenceItemsPerEvent(),
                p.maxEvidenceItemsPerTargetGroup(),
                p.maxMechanismSteps(),
                p.maxAlternativeCauses(),
                p.maxRationaleChars(),
                p.maxTargetsPerBatch(),
                p.maxSourcesPerTarget(),
                p.maxPairsPerBatch(),
                p.batchPlanningWindow(),
                p.maxUniqueEventsPerBatch(),
                p.maxEvidenceItemsPerBatch(),
                p.maxEstimatedInputTokens(),
                p.maxEstimatedOutputTokens(),
                p.onlineMaxBatchWait(),
                p.backfillMaxBatchWait(),
                p.qualityHighConfidenceThreshold(),
                p.premiumEscalationEnabled(),
                p.escalateInsufficientWithUnusedEvidence(),
                p.publishDegradedStandardOnPremiumFailure(),
                p.crossGroupObservationsEnabled(),
                p.providerMaxAttempts(),
                p.pairRedriveAttempts(),
                p.retryBaseDelay(),
                p.lease(),
                p.pairAnalysisReuseEnabled());
    }

    @Bean
    AnalysisTokenEstimator causalTokenEstimator(CausalityProperties properties, CausalPromptResources resources) {
        return new CharacterTokenEstimator(
                properties.tokenEstimatorVersion() + "+" + properties.provider() + "+" + properties.standardModelRoute()
                        + "+" + properties.premiumModelRoute(),
                resources.stablePrefix().length() + resources.userTemplate().length(),
                properties.tokenSafetyMargin(),
                properties.reservedOutputTokensPerPair());
    }

    @Bean
    TemporalRelationAnalyzer temporalRelationAnalyzer(AnalysisSettings settings) {
        return new TemporalRelationAnalyzer(settings.temporalPolicyVersion());
    }

    @Bean
    BatchAssembler causalBatchAssembler(AnalysisSettings settings, AnalysisTokenEstimator estimator) {
        return new BatchAssembler(settings, estimator);
    }

    @Bean
    AnalysisBatchCapacity causalAnalysisBatchCapacity() {
        return chunks -> {
            var selection = BenchmarkDispatchFence.selectAnalysisChunks(chunks.stream()
                    .map(chunk -> new BenchmarkDispatchFence.AnalysisChunk(
                            chunk.key(),
                            chunk.pairWork().entrySet().stream()
                                    .collect(Collectors.toMap(
                                            Map.Entry::getKey,
                                            entry -> BenchmarkDispatchFence.PairChannel.valueOf(
                                                    entry.getValue().name())))))
                    .toList());
            return new AnalysisBatchCapacity.Selection(selection.admittedChunkKeys(), selection.deferredReasons());
        };
    }

    @Bean
    CausalityTransactions causalityTransactions(TransactionTemplate transactions) {
        return new CausalityTransactions() {
            @Override
            public <T> T inTransaction(Supplier<T> work) {
                return transactions.execute(status -> work.get());
            }
        };
    }

    @Bean
    CausalityClock causalityClock() {
        return Instant::now;
    }

    @Bean
    PaidWorkWindow paidWorkWindow(PaidCallGate calls, ObjectProvider<PaidRunControl> controls) {
        if (!calls.enabled()) return PaidWorkWindow.unrestricted();
        return () -> {
            var control = controls.getIfAvailable();
            if (control == null) return PaidWorkWindow.State.unavailable("PAID_RUN_CONTROL_UNAVAILABLE");
            var current = control.current();
            if (current.isEmpty()) return PaidWorkWindow.State.unavailable("NO_ACTIVE_PAID_RUN");
            var run = current.orElseThrow();
            if ("ACTIVE".equals(run.status())) return PaidWorkWindow.State.active(run.runId());
            var reason = run.stopReason();
            if (reason == null || reason.isBlank()) reason = "RUN_" + run.status();
            return PaidWorkWindow.State.unavailable(reason);
        };
    }

    @Bean
    HydrateOpenCandidate hydrateOpenCandidate(
            OpenCandidateHydrationStore store,
            OpenHypothesisSnapshotFactory snapshots,
            CausalHypothesisLedger ledger,
            CausalityClock clock,
            CausalityProperties properties) {
        return new HydrateOpenCandidate(
                store,
                snapshots,
                ledger,
                clock,
                properties.lease(),
                properties.retryBaseDelay(),
                properties.providerMaxAttempts());
    }

    @Bean
    ProcessOpenHypothesisWork processOpenHypothesisWork(
            OpenHypothesisWorkStore store,
            LlmCausalRelationAnalyzer analyzer,
            AnalysisSettings settings,
            CausalityClock clock,
            CausalityProperties properties,
            PaidWorkWindow paidWork) {
        return new ProcessOpenHypothesisWork(
                store,
                analyzer,
                settings,
                clock,
                properties.lease(),
                properties.retryBaseDelay(),
                properties.providerMaxAttempts(),
                paidWork);
    }

    @Bean
    ProcessOpenModelReview processOpenModelReview(
            OpenModelReviewWorkStore store,
            OpenModelAdjudicator adjudicator,
            CausalityClock clock,
            CausalityProperties properties,
            ModelReviewSpendLimit spendLimit,
            PaidWorkWindow paidWork) {
        return new ProcessOpenModelReview(
                store,
                adjudicator,
                clock,
                properties.lease(),
                properties.reviewRetryBaseDelay(),
                properties.reviewRetryMaxDelay(),
                properties.providerMaxAttempts(),
                spendLimit,
                paidWork);
    }

    @Bean
    AnalyzeCausalBatch analyzeCausalBatch(
            AnalysisSettings settings,
            CausalAnalysisStore store,
            CausalAnalysisContextProvider context,
            LlmCausalRelationAnalyzer analyzer,
            AnalysisTokenEstimator estimator,
            CausalAssessmentPublisher publisher,
            CausalityTransactions transactions,
            CausalityClock clock,
            CausalityTelemetry telemetry,
            TemporalRelationAnalyzer temporal,
            BatchAssembler assembler,
            AnalysisBatchCapacity batchCapacity) {
        var planner = new GroupPlanner(
                settings, temporal, assembler, analyzer.descriptor().canonical());
        return new AnalyzeCausalBatch(
                settings,
                store,
                context,
                analyzer,
                estimator,
                publisher,
                transactions,
                clock,
                telemetry,
                planner,
                assembler,
                batchCapacity);
    }

    @Bean
    RegisterCandidateInput registerCandidateInput(
            CausalAnalysisStore store,
            CausalityTransactions transactions,
            CausalityClock clock,
            CausalityTelemetry telemetry) {
        return new RegisterCandidateInput(store, transactions, clock, telemetry);
    }

    @Bean
    RegisterModelReviewRequest registerModelReviewRequest(
            CausalModelReviewRequestStore store,
            CausalModelReviewStore reviews,
            CausalModelReviewPublisher publisher,
            CausalityTelemetry telemetry,
            CausalAnalysisResultReader analysis) {
        return new RegisterModelReviewRequest(store, reviews, publisher, telemetry, analysis);
    }

    @Bean
    RedriveFailedCausalGroups redriveFailedCausalGroups(
            CausalAnalysisStore store, CausalityTransactions transactions, CausalityClock clock) {
        return new RedriveFailedCausalGroups(store, transactions, clock);
    }

    @Bean
    AnalysisSpendLimit analysisSpendLimit(CausalAnalysisSpendReader reader, CausalityProperties properties) {
        return new AnalysisSpendLimit(
                reader,
                properties.analysisDailyBudgetUsd(),
                properties.lunaInputCostPerMillionUsd(),
                properties.lunaOutputCostPerMillionUsd());
    }

    @Bean
    ModelReviewSpendLimit modelReviewSpendLimit(CausalModelReviewCallStore calls, CausalityProperties properties) {
        return new ModelReviewSpendLimit(
                calls,
                properties.adjudicationDailyBudgetUsd(),
                properties.terraInputCostPerMillionUsd(),
                properties.terraOutputCostPerMillionUsd(),
                properties.solInputCostPerMillionUsd(),
                properties.solOutputCostPerMillionUsd());
    }

    @Bean
    ProcessModelReview processModelReview(
            CausalModelReviewWorkStore work,
            CausalModelReviewStore reviews,
            CausalModelReviewPublisher publisher,
            CausalModelReviewRequestStore requests,
            CausalAnalysisResultReader analysis,
            CausalModelAdjudicator adjudicator,
            CausalityClock clock,
            CausalityTransactions transactions,
            CausalityProperties properties,
            CausalityTelemetry telemetry,
            ModelReviewSpendLimit spendLimit,
            ObjectMapper objectMapper) {
        return new ProcessModelReview(
                work,
                reviews,
                publisher,
                requests,
                analysis,
                adjudicator,
                clock,
                transactions,
                properties.lease(),
                properties.reviewRetryBaseDelay(),
                properties.reviewRetryMaxDelay(),
                properties.providerMaxAttempts(),
                telemetry,
                spendLimit,
                properties.reviewTerraMaxInflight(),
                properties.reviewSolMaxInflight(),
                new JacksonVerificationReportMaterializer(objectMapper));
    }
}
