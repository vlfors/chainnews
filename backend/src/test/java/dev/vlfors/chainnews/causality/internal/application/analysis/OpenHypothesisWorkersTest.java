package dev.vlfors.chainnews.causality.internal.application.analysis;

import dev.vlfors.chainnews.BenchmarkDispatchFence;
import dev.vlfors.chainnews.causality.analysisresults.CausalEndpointSnapshot;
import dev.vlfors.chainnews.causality.analysisresults.CausalHypothesisLedger;
import dev.vlfors.chainnews.causality.analysisresults.CausalHypothesisSnapshot;
import dev.vlfors.chainnews.causality.analysisresults.CausalPropositionSnapshot;
import dev.vlfors.chainnews.causality.analysisresults.OpenAssessmentVerification;
import dev.vlfors.chainnews.causality.analysisresults.PropositionAwareDossier;
import dev.vlfors.chainnews.causality.internal.application.port.CausalityClock;
import dev.vlfors.chainnews.causality.internal.application.port.CausalModelReviewCallStore;
import dev.vlfors.chainnews.causality.internal.application.port.OpenCandidateHydrationStore;
import dev.vlfors.chainnews.causality.internal.application.port.OpenHypothesisSnapshotFactory;
import dev.vlfors.chainnews.causality.internal.application.port.OpenHypothesisWorkStore;
import dev.vlfors.chainnews.causality.internal.application.port.OpenModelAdjudicator;
import dev.vlfors.chainnews.causality.internal.application.port.OpenModelReviewWorkStore;
import dev.vlfors.chainnews.causality.internal.application.port.PaidWorkWindow;
import dev.vlfors.chainnews.causality.internal.domain.CausalAssessment;
import dev.vlfors.chainnews.causality.internal.domain.CausalFingerprint;
import dev.vlfors.chainnews.causality.internal.domain.CausalModelRelationType;
import dev.vlfors.chainnews.causality.internal.domain.CausalModelReviewOutcome;
import dev.vlfors.chainnews.causality.internal.domain.CausalModelTier;
import dev.vlfors.chainnews.events.causalendpoints.CausalEndpointReference;
import dev.vlfors.chainnews.llmbudget.admission.PaidBudgetBlockedException;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class OpenHypothesisWorkersTest {
    private static final Instant NOW = Instant.parse("2026-11-16T12:00:00Z");

    @Test
    void hydrationRegistersTheImmutableSnapshotAndCompletesTheIntake() {
        var store = mock(OpenCandidateHydrationStore.class);
        var factory = mock(OpenHypothesisSnapshotFactory.class);
        var ledger = mock(CausalHypothesisLedger.class);
        var clock = (CausalityClock) () -> NOW;
        var candidate = candidate();
        var snapshot = hypothesis(candidate.candidateId());
        when(store.claim(NOW, Duration.ofMinutes(10))).thenReturn(Optional.of(candidate));
        when(factory.capture(candidate)).thenReturn(snapshot);
        var useCase = new HydrateOpenCandidate(
                store, factory, ledger, clock, Duration.ofMinutes(10), Duration.ofSeconds(10), 3);

        assertThat(useCase.runOnce()).isEqualTo(HydrateOpenCandidate.Outcome.REGISTERED);

        verify(ledger).register(snapshot, NOW);
        verify(store).complete(candidate, snapshot.hypothesisId(), NOW);
    }

    @Test
    void analysisDefersUnboundMentionBeforeTheProviderCall() {
        var store = mock(OpenHypothesisWorkStore.class);
        @SuppressWarnings("unchecked")
        var analyzer = (RelationAnalyzer<AnalysisBatchInput, AnalysisBatchOutput>) mock(RelationAnalyzer.class);
        var settings = mock(AnalysisSettings.class);
        when(settings.maxMechanismSteps()).thenReturn(6);
        when(settings.maxAlternativeCauses()).thenReturn(3);
        when(settings.maxTextChars()).thenReturn(400);
        when(settings.standardEvidencePerEvent()).thenReturn(4);
        var snapshot = hypothesis(UUID.randomUUID());
        var work = new OpenHypothesisWorkStore.ClaimedWork(
                snapshot.hypothesisId(),
                1,
                OpenHypothesisWorkStore.Action.ANALYZE,
                snapshot.paidWorkKey(),
                1,
                UUID.randomUUID(),
                snapshot);
        when(store.claim(NOW, Duration.ofMinutes(10))).thenReturn(Optional.of(work));
        when(store.executable(work)).thenReturn(true);
        when(analyzer.descriptor()).thenReturn(new AnalyzerDescriptor("scripted", "v1", Map.of()));
        var call = new ProviderCall(
                "scripted",
                "test",
                ModelRoute.STANDARD,
                10,
                10,
                0L,
                1,
                "stop",
                "a".repeat(64),
                "b".repeat(64),
                false,
                "{}");
        when(analyzer.analyze(any()))
                .thenReturn(new AnalysisBatchOutput(
                        List.of(new AnalysisBatchOutput.OutputGroup(
                                "g1",
                                List.of(new AnalysisBatchOutput.OutputPair(
                                        "c1", CausalAssessment.missingGroundedContext())),
                                List.of(),
                                List.of(),
                                List.of(),
                                List.of())),
                        List.of(),
                        call));
        var useCase = new ProcessOpenHypothesisWork(
                store, analyzer, settings, () -> NOW, Duration.ofMinutes(10), Duration.ofSeconds(10), 3);

        assertThat(useCase.runOnce().outcome()).isEqualTo(ProcessOpenHypothesisWork.Outcome.COMPLETED);

        verify(analyzer, never()).analyze(any());
        verify(store).completeWithoutAnalysis(work, "UNRESOLVED_ENDPOINT", NOW);
    }

    @Test
    void semanticHypothesisIsNotPresentedToTheModelAsASourceRelationClaim() {
        var source = endpoint(UUID.randomUUID(), CausalEndpointSnapshot.Kind.EVENT, UUID.randomUUID(), "PRICE_RISE");
        var target = endpoint(UUID.randomUUID(), CausalEndpointSnapshot.Kind.EVENT, UUID.randomUUID(), "PRICE_FALL");
        var proposition = CausalPropositionSnapshot.capture(
                CausalPropositionSnapshot.Operator.CONTRIBUTES_TO,
                CausalPropositionSnapshot.Polarity.POSITIVE,
                CausalPropositionSnapshot.Modality.OCCURRED,
                List.of(),
                "price rise may contribute to price fall");
        var snapshot = CausalHypothesisSnapshot.capture(
                UUID.randomUUID(), 1, source, target, proposition, "SEMANTIC", Set.of("SEMANTIC"), Set.of());

        var dossier = PropositionAwareDossier.capture(
                UUID.randomUUID(),
                snapshot,
                Set.of(
                        source.evidence().getFirst().provenanceFingerprint(),
                        target.evidence().getFirst().provenanceFingerprint()));

        assertThat(dossier.evidenceCatalog()).noneMatch(item -> "RELATION_CLAIM".equals(item.kind()));
        assertThat(dossier.evidenceIds()).doesNotContain(proposition.materialFingerprint());
    }

    @Test
    void localPairQuotaDefersOpenAnalysisWithoutConsumingTechnicalRetries() {
        var store = mock(OpenHypothesisWorkStore.class);
        @SuppressWarnings("unchecked")
        var analyzer = (RelationAnalyzer<AnalysisBatchInput, AnalysisBatchOutput>) mock(RelationAnalyzer.class);
        var settings = mock(AnalysisSettings.class);
        when(settings.standardEvidencePerEvent()).thenReturn(4);
        var snapshot = boundHypothesis();
        var work = new OpenHypothesisWorkStore.ClaimedWork(
                snapshot.hypothesisId(),
                1,
                OpenHypothesisWorkStore.Action.ANALYZE,
                snapshot.paidWorkKey(),
                1,
                UUID.randomUUID(),
                snapshot);
        when(store.claim(NOW, Duration.ofMinutes(10))).thenReturn(Optional.of(work));
        when(store.executable(work)).thenReturn(true);
        when(analyzer.analyze(any()))
                .thenThrow(new BenchmarkDispatchFence.BenchmarkDispatchDeferredException("UNIQUE_PAIR_LIMIT"));
        var useCase = new ProcessOpenHypothesisWork(
                store, analyzer, settings, () -> NOW, Duration.ofMinutes(10), Duration.ofSeconds(10), 3);

        assertThat(useCase.runOnce())
                .isEqualTo(new ProcessOpenHypothesisWork.Result(
                        ProcessOpenHypothesisWork.Outcome.BUDGET_BLOCKED, "UNIQUE_PAIR_LIMIT"));

        verify(store).defer(work, "UNIQUE_PAIR_LIMIT", NOW, Duration.ofSeconds(10));
        verify(store, never()).fail(any(), any(), any(), any(), anyInt());
        verify(store, never()).completeAnalysis(any(), any(), any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void paidRunBudgetBlockDefersOpenAnalysisWithoutConsumingTechnicalRetries() {
        var store = mock(OpenHypothesisWorkStore.class);
        @SuppressWarnings("unchecked")
        var analyzer = (RelationAnalyzer<AnalysisBatchInput, AnalysisBatchOutput>) mock(RelationAnalyzer.class);
        var settings = mock(AnalysisSettings.class);
        when(settings.standardEvidencePerEvent()).thenReturn(4);
        var snapshot = boundHypothesis();
        var work = new OpenHypothesisWorkStore.ClaimedWork(
                snapshot.hypothesisId(),
                1,
                OpenHypothesisWorkStore.Action.ANALYZE,
                snapshot.paidWorkKey(),
                1,
                UUID.randomUUID(),
                snapshot);
        when(store.claim(NOW, Duration.ofMinutes(10))).thenReturn(Optional.of(work));
        when(store.executable(work)).thenReturn(true);
        when(analyzer.analyze(any())).thenThrow(new PaidBudgetBlockedException("NO_ACTIVE_PAID_RUN"));
        var useCase = new ProcessOpenHypothesisWork(
                store, analyzer, settings, () -> NOW, Duration.ofMinutes(10), Duration.ofSeconds(10), 3);

        assertThat(useCase.runOnce())
                .isEqualTo(new ProcessOpenHypothesisWork.Result(
                        ProcessOpenHypothesisWork.Outcome.BUDGET_BLOCKED, "NO_ACTIVE_PAID_RUN"));

        verify(store).defer(work, "NO_ACTIVE_PAID_RUN", NOW, Duration.ofSeconds(10));
        verify(store, never()).fail(any(), any(), any(), any(), anyInt());
    }

    @Test
    void unavailablePaidWindowBlocksReadyAnalysisBeforeItIsClaimed() {
        var store = mock(OpenHypothesisWorkStore.class);
        @SuppressWarnings("unchecked")
        var analyzer = (RelationAnalyzer<AnalysisBatchInput, AnalysisBatchOutput>) mock(RelationAnalyzer.class);
        var useCase = new ProcessOpenHypothesisWork(
                store,
                analyzer,
                mock(AnalysisSettings.class),
                () -> NOW,
                Duration.ofMinutes(10),
                Duration.ofSeconds(10),
                3,
                () -> PaidWorkWindow.State.unavailable("NO_ACTIVE_PAID_RUN"));

        assertThat(useCase.runOnce())
                .isEqualTo(new ProcessOpenHypothesisWork.Result(
                        ProcessOpenHypothesisWork.Outcome.BUDGET_BLOCKED, "NO_ACTIVE_PAID_RUN"));

        verify(store).blockReady("NO_ACTIVE_PAID_RUN", NOW);
        verify(store, never()).claim(any(), any());
        verifyNoInteractions(analyzer);
    }

    @Test
    void activePaidWindowResumesBlockedAnalysisBeforeClaiming() {
        var store = mock(OpenHypothesisWorkStore.class);
        @SuppressWarnings("unchecked")
        var analyzer = (RelationAnalyzer<AnalysisBatchInput, AnalysisBatchOutput>) mock(RelationAnalyzer.class);
        when(store.claim(NOW, Duration.ofMinutes(10))).thenReturn(Optional.empty());
        var useCase = new ProcessOpenHypothesisWork(
                store,
                analyzer,
                mock(AnalysisSettings.class),
                () -> NOW,
                Duration.ofMinutes(10),
                Duration.ofSeconds(10),
                3,
                () -> PaidWorkWindow.State.active(UUID.randomUUID()));

        assertThat(useCase.runOnce().outcome()).isEqualTo(ProcessOpenHypothesisWork.Outcome.IDLE);

        var order = Mockito.inOrder(store);
        order.verify(store).resumeBudgetBlocked(NOW);
        order.verify(store).claim(NOW, Duration.ofMinutes(10));
    }

    @Test
    void failedOpenAnalysisUsesExponentialBackoff() {
        var store = mock(OpenHypothesisWorkStore.class);
        @SuppressWarnings("unchecked")
        var analyzer = (RelationAnalyzer<AnalysisBatchInput, AnalysisBatchOutput>) mock(RelationAnalyzer.class);
        var settings = mock(AnalysisSettings.class);
        when(settings.standardEvidencePerEvent()).thenReturn(4);
        var snapshot = boundHypothesis();
        var first = new OpenHypothesisWorkStore.ClaimedWork(
                snapshot.hypothesisId(),
                1,
                OpenHypothesisWorkStore.Action.ANALYZE,
                snapshot.paidWorkKey(),
                1,
                UUID.randomUUID(),
                snapshot);
        var second = new OpenHypothesisWorkStore.ClaimedWork(
                snapshot.hypothesisId(),
                1,
                OpenHypothesisWorkStore.Action.ANALYZE,
                snapshot.paidWorkKey(),
                2,
                UUID.randomUUID(),
                snapshot);
        when(store.claim(NOW, Duration.ofMinutes(10))).thenReturn(Optional.of(first), Optional.of(second));
        when(store.executable(first)).thenReturn(true);
        when(store.executable(second)).thenReturn(true);
        when(analyzer.analyze(any())).thenThrow(new ProviderCallException("timeout", null));
        var useCase = new ProcessOpenHypothesisWork(
                store, analyzer, settings, () -> NOW, Duration.ofMinutes(10), Duration.ofSeconds(10), 3);

        assertThat(useCase.runOnce().outcome()).isEqualTo(ProcessOpenHypothesisWork.Outcome.RETRY_SCHEDULED);
        assertThat(useCase.runOnce().outcome()).isEqualTo(ProcessOpenHypothesisWork.Outcome.RETRY_SCHEDULED);

        verify(store).fail(first, "PROVIDERCALLEXCEPTION", NOW, Duration.ofSeconds(10), 3);
        verify(store).fail(second, "PROVIDERCALLEXCEPTION", NOW, Duration.ofSeconds(20), 3);
    }

    @Test
    void terraConflictSchedulesSolWithoutPublishingATerraDecision() {
        var store = mock(OpenModelReviewWorkStore.class);
        var adjudicator = mock(OpenModelAdjudicator.class);
        var snapshot = hypothesis(UUID.randomUUID());
        var analysisId = UUID.randomUUID();
        var dossier = PropositionAwareDossier.capture(
                analysisId,
                snapshot,
                Set.of(
                        snapshot.source().evidence().getFirst().provenanceFingerprint(),
                        snapshot.target().evidence().getFirst().provenanceFingerprint()));
        var verification = OpenAssessmentVerification.capture(
                "UNDETERMINED", true, true, false, "CONCLUSION_NOT_SUPPORTED", List.of("CONCLUSION_NOT_SUPPORTED"));
        var review = new OpenPendingModelReview(
                UUID.randomUUID(),
                analysisId,
                CausalModelTier.TERRA,
                1,
                UUID.randomUUID(),
                dossier,
                CausalFixtures.supported(dossier.evidenceCatalog().getFirst().evidenceId()),
                verification,
                null,
                true);
        var verdict = new ModelReviewVerdict(
                CausalModelReviewOutcome.LLM_REJECT,
                null,
                0.7,
                List.of("CORRELATION_ONLY"),
                List.of(dossier.evidenceCatalog().getFirst().evidenceId()),
                "ordered",
                "unsupported",
                "alternatives remain",
                "No sufficient causal support.");
        var result = new OpenModelAdjudication(verdict, 100, 20, 0L, 15);
        when(store.claim(NOW, Duration.ofMinutes(10))).thenReturn(Optional.of(review));
        when(adjudicator.adjudicate(review)).thenReturn(result);
        var useCase = new ProcessOpenModelReview(
                store, adjudicator, () -> NOW, Duration.ofMinutes(10), Duration.ofSeconds(10), 3);

        assertThat(useCase.runOnce().outcome()).isEqualTo(ProcessOpenModelReview.Outcome.COMPLETED);

        verify(store).markProviderDispatched(review, NOW);
        verify(store).complete(eq(review), eq(result), eq(true), isNull(), eq(NOW));
    }

    @Test
    void terraDecisionAfterLunaUncertaintyCompletesWithoutSol() {
        var store = mock(OpenModelReviewWorkStore.class);
        var adjudicator = mock(OpenModelAdjudicator.class);
        var snapshot = hypothesis(UUID.randomUUID());
        var analysisId = UUID.randomUUID();
        var dossier = PropositionAwareDossier.capture(
                analysisId,
                snapshot,
                Set.of(
                        snapshot.source().evidence().getFirst().provenanceFingerprint(),
                        snapshot.target().evidence().getFirst().provenanceFingerprint()));
        var verification = OpenAssessmentVerification.capture(
                "UNDETERMINED", true, true, false, "CONCLUSION_NOT_SUPPORTED", List.of("CONCLUSION_NOT_SUPPORTED"));
        var review = new OpenPendingModelReview(
                UUID.randomUUID(),
                analysisId,
                CausalModelTier.TERRA,
                1,
                UUID.randomUUID(),
                dossier,
                CausalAssessment.missingGroundedContext(),
                verification,
                null,
                true);
        var verdict = new ModelReviewVerdict(
                CausalModelReviewOutcome.LLM_ACCEPT,
                CausalModelRelationType.CONTRIBUTES_TO,
                0.7,
                List.of("SUPPORTED"),
                List.of(dossier.evidenceCatalog().getFirst().evidenceId()),
                "ordered",
                "grounded",
                "material alternative considered",
                "Sufficient causal support.");
        var result = new OpenModelAdjudication(verdict, 100, 20, 0L, 15);
        when(store.claim(NOW, Duration.ofMinutes(10))).thenReturn(Optional.of(review));
        when(adjudicator.adjudicate(review)).thenReturn(result);
        var useCase = new ProcessOpenModelReview(
                store, adjudicator, () -> NOW, Duration.ofMinutes(10), Duration.ofSeconds(10), 3);

        assertThat(useCase.runOnce().outcome()).isEqualTo(ProcessOpenModelReview.Outcome.COMPLETED);

        var decision = ArgumentCaptor.forClass(OpenModelReviewWorkStore.OpenDecision.class);
        verify(store).complete(eq(review), eq(result), eq(false), decision.capture(), eq(NOW));
        assertThat(decision.getValue().outcome()).isEqualTo("LLM_ACCEPT");
    }

    @Test
    void failingToSaveAnOpenReviewKeepsItsPaidDispatchFenced() {
        var store = mock(OpenModelReviewWorkStore.class);
        var adjudicator = mock(OpenModelAdjudicator.class);
        var snapshot = hypothesis(UUID.randomUUID());
        var analysisId = UUID.randomUUID();
        var dossier = PropositionAwareDossier.capture(
                analysisId,
                snapshot,
                Set.of(
                        snapshot.source().evidence().getFirst().provenanceFingerprint(),
                        snapshot.target().evidence().getFirst().provenanceFingerprint()));
        var review = new OpenPendingModelReview(
                UUID.randomUUID(),
                analysisId,
                CausalModelTier.TERRA,
                1,
                UUID.randomUUID(),
                dossier,
                CausalAssessment.missingGroundedContext(),
                OpenAssessmentVerification.capture(
                        "UNDETERMINED",
                        true,
                        true,
                        false,
                        "CONCLUSION_NOT_SUPPORTED",
                        List.of("CONCLUSION_NOT_SUPPORTED")),
                null,
                true);
        var verdict = new ModelReviewVerdict(
                CausalModelReviewOutcome.LLM_REJECT,
                null,
                0.7,
                List.of("CORRELATION_ONLY"),
                List.of(dossier.evidenceCatalog().getFirst().evidenceId()),
                "ordered",
                "unsupported",
                "alternatives remain",
                "No sufficient causal support.");
        var result = new OpenModelAdjudication(verdict, 100, 20, 0L, 15);
        var lease = Duration.ofMinutes(10);
        when(store.claim(NOW, lease)).thenReturn(Optional.of(review));
        when(adjudicator.adjudicate(review)).thenReturn(result);
        var databaseFailure = new IllegalStateException("database unavailable");
        doThrow(databaseFailure).when(store).complete(eq(review), eq(result), eq(false), any(), eq(NOW));
        var useCase = new ProcessOpenModelReview(store, adjudicator, () -> NOW, lease, Duration.ofSeconds(10), 3);

        assertThatThrownBy(useCase::runOnce).isSameAs(databaseFailure);

        verify(store).markProviderDispatched(review, NOW);
        verify(adjudicator).adjudicate(review);
        verify(store, never()).fail(any(), any(), any(), any(), any(), any(), anyInt());
        verify(store, never()).block(any(), any(), any());
    }

    @Test
    void failedOpenReviewUsesExponentialBackoff() {
        var store = mock(OpenModelReviewWorkStore.class);
        var adjudicator = mock(OpenModelAdjudicator.class);
        var snapshot = hypothesis(UUID.randomUUID());
        var analysisId = UUID.randomUUID();
        var dossier = PropositionAwareDossier.capture(
                analysisId,
                snapshot,
                Set.of(
                        snapshot.source().evidence().getFirst().provenanceFingerprint(),
                        snapshot.target().evidence().getFirst().provenanceFingerprint()));
        var first = new OpenPendingModelReview(
                UUID.randomUUID(),
                analysisId,
                CausalModelTier.TERRA,
                1,
                UUID.randomUUID(),
                dossier,
                CausalAssessment.missingGroundedContext(),
                OpenAssessmentVerification.capture(
                        "UNDETERMINED",
                        true,
                        true,
                        false,
                        "CONCLUSION_NOT_SUPPORTED",
                        List.of("CONCLUSION_NOT_SUPPORTED")),
                null,
                true);
        var second = new OpenPendingModelReview(
                UUID.randomUUID(),
                analysisId,
                CausalModelTier.TERRA,
                2,
                UUID.randomUUID(),
                dossier,
                CausalAssessment.missingGroundedContext(),
                first.verification(),
                null,
                true);
        when(store.claim(NOW, Duration.ofMinutes(10))).thenReturn(Optional.of(first), Optional.of(second));
        when(adjudicator.adjudicate(any())).thenThrow(new ProviderCallException("timeout", null));
        var useCase = new ProcessOpenModelReview(
                store,
                adjudicator,
                () -> NOW,
                Duration.ofMinutes(10),
                Duration.ofMinutes(1),
                Duration.ofMinutes(10),
                3,
                ModelReviewSpendLimit.unlimited());

        assertThat(useCase.runOnce().outcome()).isEqualTo(ProcessOpenModelReview.Outcome.RETRY_SCHEDULED);
        assertThat(useCase.runOnce().outcome()).isEqualTo(ProcessOpenModelReview.Outcome.RETRY_SCHEDULED);

        verify(store).fail(first, "PROVIDERCALLEXCEPTION", "RUNTIME", "timeout", NOW, Duration.ofMinutes(1), 3);
        verify(store).fail(second, "PROVIDERCALLEXCEPTION", "RUNTIME", "timeout", NOW, Duration.ofMinutes(2), 3);
    }

    @Test
    void runBudgetStopBlocksClaimedOpenReviewWithoutSchedulingProviderRetry() {
        var store = mock(OpenModelReviewWorkStore.class);
        var adjudicator = mock(OpenModelAdjudicator.class);
        var snapshot = hypothesis(UUID.randomUUID());
        var analysisId = UUID.randomUUID();
        var dossier = PropositionAwareDossier.capture(
                analysisId,
                snapshot,
                Set.of(
                        snapshot.source().evidence().getFirst().provenanceFingerprint(),
                        snapshot.target().evidence().getFirst().provenanceFingerprint()));
        var review = new OpenPendingModelReview(
                UUID.randomUUID(),
                analysisId,
                CausalModelTier.TERRA,
                1,
                UUID.randomUUID(),
                dossier,
                CausalAssessment.missingGroundedContext(),
                OpenAssessmentVerification.capture(
                        "UNDETERMINED",
                        true,
                        true,
                        false,
                        "CONCLUSION_NOT_SUPPORTED",
                        List.of("CONCLUSION_NOT_SUPPORTED")),
                null,
                true);
        when(store.claim(NOW, Duration.ofMinutes(10))).thenReturn(Optional.of(review));
        when(adjudicator.adjudicate(review)).thenThrow(new PaidBudgetBlockedException("RUN_CALL_LIMIT"));
        var useCase = new ProcessOpenModelReview(
                store,
                adjudicator,
                () -> NOW,
                Duration.ofMinutes(10),
                Duration.ofMinutes(1),
                Duration.ofMinutes(10),
                3,
                ModelReviewSpendLimit.unlimited());

        assertThat(useCase.runOnce())
                .isEqualTo(new ProcessOpenModelReview.Result(
                        ProcessOpenModelReview.Outcome.BUDGET_BLOCKED, "RUN_CALL_LIMIT"));

        verify(store).markProviderDispatched(review, NOW);
        verify(store).block(review, "RUN_CALL_LIMIT", NOW);
        verify(store, never()).fail(any(), any(), any(), any(), anyInt());
    }

    @Test
    void openReviewFailureKeepsTheReserveUntilItsTerminalAttempt() {
        var store = mock(OpenModelReviewWorkStore.class);
        var adjudicator = mock(OpenModelAdjudicator.class);
        var snapshot = hypothesis(UUID.randomUUID());
        var analysisId = UUID.randomUUID();
        var dossier = PropositionAwareDossier.capture(
                analysisId,
                snapshot,
                Set.of(
                        snapshot.source().evidence().getFirst().provenanceFingerprint(),
                        snapshot.target().evidence().getFirst().provenanceFingerprint()));
        var first = new OpenPendingModelReview(
                UUID.randomUUID(),
                analysisId,
                CausalModelTier.TERRA,
                1,
                UUID.randomUUID(),
                dossier,
                CausalAssessment.missingGroundedContext(),
                OpenAssessmentVerification.capture(
                        "UNDETERMINED",
                        true,
                        true,
                        false,
                        "CONCLUSION_NOT_SUPPORTED",
                        List.of("CONCLUSION_NOT_SUPPORTED")),
                null,
                true);
        var terminal = new OpenPendingModelReview(
                UUID.randomUUID(),
                analysisId,
                CausalModelTier.TERRA,
                3,
                UUID.randomUUID(),
                dossier,
                CausalAssessment.missingGroundedContext(),
                first.verification(),
                null,
                true);
        var pairKey = "open:" + snapshot.paidWorkKey();
        BenchmarkDispatchFence.configure(new BenchmarkDispatchFence.Limits(10, 10, 20, 10, 0, 0, 10_000, 10_000, 2));
        try {
            BenchmarkDispatchFence.admitAnalysis(Map.of(pairKey, BenchmarkDispatchFence.PairChannel.OPEN_ENDPOINT));
            BenchmarkDispatchFence.admitReview(pairKey, "TERRA");
            assertThat(BenchmarkDispatchFence.snapshot().reservedReviewCalls()).isEqualTo(1);
            when(store.claim(NOW, Duration.ofMinutes(10))).thenReturn(Optional.of(first), Optional.of(terminal));
            when(adjudicator.adjudicate(any())).thenThrow(new CausalityContractException("invalid response"));
            var useCase = new ProcessOpenModelReview(
                    store,
                    adjudicator,
                    () -> NOW,
                    Duration.ofMinutes(10),
                    Duration.ofMinutes(1),
                    Duration.ofMinutes(10),
                    3,
                    ModelReviewSpendLimit.unlimited());

            assertThat(useCase.runOnce().outcome()).isEqualTo(ProcessOpenModelReview.Outcome.RETRY_SCHEDULED);
            assertThat(BenchmarkDispatchFence.snapshot().reservedReviewCalls()).isEqualTo(1);
            assertThat(useCase.runOnce().outcome()).isEqualTo(ProcessOpenModelReview.Outcome.RETRY_SCHEDULED);

            verify(store)
                    .fail(
                            first,
                            "CAUSALITYCONTRACTEXCEPTION",
                            "CAUSALITY_CONTRACT",
                            "invalid response",
                            NOW,
                            Duration.ofMinutes(1),
                            3);
            verify(store)
                    .fail(
                            terminal,
                            "CAUSALITYCONTRACTEXCEPTION",
                            "CAUSALITY_CONTRACT",
                            "invalid response",
                            NOW,
                            Duration.ofMinutes(4),
                            3);
            assertThat(BenchmarkDispatchFence.snapshot().reservedReviewCalls()).isZero();
        } finally {
            BenchmarkDispatchFence.reset();
        }
    }

    @Test
    void exhaustedOpenReviewBudgetIsPersistedInsteadOfLookingIdle() {
        var store = mock(OpenModelReviewWorkStore.class);
        var adjudicator = mock(OpenModelAdjudicator.class);
        var calls = mock(CausalModelReviewCallStore.class);
        when(calls.tokensSince(NOW.minus(ModelReviewSpendLimit.WINDOW)))
                .thenReturn(List.of(new CausalModelReviewCallStore.TierTokens(CausalModelTier.TERRA, 1_000_000, 0)));
        var limit = new ModelReviewSpendLimit(calls, 0.5, 1.0, 0, 1.0, 0);
        var useCase = new ProcessOpenModelReview(
                store, adjudicator, () -> NOW, Duration.ofMinutes(10), Duration.ofSeconds(10), 3, limit);

        assertThat(useCase.runOnce())
                .isEqualTo(new ProcessOpenModelReview.Result(
                        ProcessOpenModelReview.Outcome.BUDGET_BLOCKED, "DAILY_BUDGET_EXHAUSTED"));

        verify(store).markBudgetBlocked("DAILY_BUDGET_EXHAUSTED", NOW);
        verifyNoInteractions(adjudicator);
    }

    private static OpenCandidateHydrationStore.ClaimedCandidate candidate() {
        var sourceId = UUID.randomUUID();
        var targetId = UUID.randomUUID();
        return new OpenCandidateHydrationStore.ClaimedCandidate(
                UUID.randomUUID(),
                UUID.randomUUID(),
                new CausalEndpointReference(
                        sourceId, CausalEndpointReference.Kind.MENTION, List.of(sourceId), null, 1, "1".repeat(64)),
                new CausalEndpointReference(
                        targetId,
                        CausalEndpointReference.Kind.EVENT,
                        List.of(targetId),
                        UUID.randomUUID(),
                        1,
                        "2".repeat(64)),
                1,
                "EXPLICIT_PROPOSITION",
                1);
    }

    private static CausalHypothesisSnapshot hypothesis(UUID id) {
        var source = endpoint(UUID.randomUUID(), CausalEndpointSnapshot.Kind.MENTION, null, "ETF_NET_OUTFLOW");
        var target = endpoint(UUID.randomUUID(), CausalEndpointSnapshot.Kind.EVENT, UUID.randomUUID(), "PRICE_DECLINE");
        var proposition = CausalPropositionSnapshot.capture(
                CausalPropositionSnapshot.Operator.CONTRIBUTES_TO,
                CausalPropositionSnapshot.Polarity.POSITIVE,
                CausalPropositionSnapshot.Modality.OCCURRED,
                List.of(),
                "ETF outflows contributed to selling pressure");
        return CausalHypothesisSnapshot.capture(
                id,
                1,
                source,
                target,
                proposition,
                "EXPLICIT_PROPOSITION",
                Set.of("EXPLICIT_PROPOSITION"),
                Set.of(UUID.randomUUID()));
    }

    private static CausalHypothesisSnapshot boundHypothesis() {
        var original = hypothesis(UUID.randomUUID());
        return CausalHypothesisSnapshot.capture(
                original.hypothesisId(),
                1,
                endpoint(UUID.randomUUID(), CausalEndpointSnapshot.Kind.EVENT, UUID.randomUUID(), "ETF_NET_OUTFLOW"),
                original.target(),
                original.proposition(),
                original.initialOrigin(),
                original.discoveryChannels(),
                original.sourceClaimIds());
    }

    private static CausalEndpointSnapshot endpoint(
            UUID endpointId, CausalEndpointSnapshot.Kind kind, UUID eventId, String predicate) {
        var fingerprint = CausalFingerprint.sha256(predicate);
        return CausalEndpointSnapshot.capture(
                endpointId,
                kind,
                List.of(endpointId),
                eventId,
                1,
                fingerprint,
                fingerprint,
                predicate,
                predicate.replace('_', ' '),
                "OCCURRED",
                List.of(),
                new CausalEndpointSnapshot.Time(null, null, null, "UNKNOWN", fingerprint),
                List.of(new CausalEndpointSnapshot.Evidence(UUID.randomUUID(), "segment-1", predicate, fingerprint)),
                List.of(new CausalEndpointSnapshot.MaterialVersion("mention", 1, fingerprint)));
    }
}
