package dev.vlfors.chainnews.causality.internal.adapter.configuration;

import dev.vlfors.chainnews.BenchmarkDispatchFence;
import dev.vlfors.chainnews.causality.internal.adapter.llm.CausalModelAvailability;
import dev.vlfors.chainnews.causality.internal.application.analysis.AnalysisSpendLimit;
import dev.vlfors.chainnews.causality.internal.application.analysis.AnalyzeCausalBatch;
import dev.vlfors.chainnews.causality.internal.application.analysis.ProcessModelReview;
import dev.vlfors.chainnews.causality.internal.application.analysis.HydrateOpenCandidate;
import dev.vlfors.chainnews.causality.internal.application.analysis.ProcessOpenHypothesisWork;
import dev.vlfors.chainnews.causality.internal.application.analysis.ProcessOpenModelReview;
import dev.vlfors.chainnews.causality.internal.application.port.CausalAnalysisStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.AfterEach;

import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.never;

class CausalityWorkerTest {

    @AfterEach
    void resetBenchmarkFence() {
        BenchmarkDispatchFence.reset();
    }

    @Test
    void dispatchFinishesTheReviewBeforeAnalysis() {
        var analyze = mock(AnalyzeCausalBatch.class);
        var reviews = mock(ProcessModelReview.class);
        var model = mock(CausalModelAvailability.class);
        var properties = mock(CausalityProperties.class);
        var spend = mock(AnalysisSpendLimit.class);
        var hydration = mock(HydrateOpenCandidate.class);
        var openWork = mock(ProcessOpenHypothesisWork.class);
        var openReviews = mock(ProcessOpenModelReview.class);
        when(model.available()).thenReturn(true);
        when(properties.adjudicationEnabled()).thenReturn(true);
        when(reviews.redriveTechnical()).thenReturn(false);
        when(reviews.runOnce()).thenReturn(ProcessModelReview.Outcome.IDLE);
        when(analyze.runOnce()).thenReturn(AnalyzeCausalBatch.Outcome.IDLE);
        when(hydration.runOnce()).thenReturn(HydrateOpenCandidate.Outcome.IDLE);
        when(openWork.runOnce())
                .thenReturn(new ProcessOpenHypothesisWork.Result(ProcessOpenHypothesisWork.Outcome.IDLE, null));
        when(openReviews.runOnce())
                .thenReturn(new ProcessOpenModelReview.Result(ProcessOpenModelReview.Outcome.IDLE, null));
        var worker = new CausalityWorker(
                analyze,
                model,
                mock(CausalAnalysisStore.class),
                properties,
                reviews,
                spend,
                hydration,
                openWork,
                openReviews);

        worker.dispatch();

        var order = inOrder(reviews, analyze);
        order.verify(reviews).runOnce();
        order.verify(analyze).runOnce();
    }

    @Test
    void pausedPaidPhaseStillHydratesOpenEndpointsWithoutStartingAnalysisOrReview() {
        var analyze = mock(AnalyzeCausalBatch.class);
        var reviews = mock(ProcessModelReview.class);
        var model = mock(CausalModelAvailability.class);
        var properties = mock(CausalityProperties.class);
        var hydration = mock(HydrateOpenCandidate.class);
        var openWork = mock(ProcessOpenHypothesisWork.class);
        var openReviews = mock(ProcessOpenModelReview.class);
        when(model.available()).thenReturn(true);
        when(properties.adjudicationEnabled()).thenReturn(true);
        when(hydration.runOnce()).thenReturn(HydrateOpenCandidate.Outcome.IDLE);
        var worker = new CausalityWorker(
                analyze,
                model,
                mock(CausalAnalysisStore.class),
                properties,
                reviews,
                mock(AnalysisSpendLimit.class),
                hydration,
                openWork,
                openReviews);
        BenchmarkDispatchFence.pausePaidAnalysis();

        worker.dispatch();

        verify(hydration).runOnce();
        verify(reviews, never()).runOnce();
        verify(analyze, never()).runOnce();
        verify(openWork, never()).runOnce();
        verify(openReviews, never()).runOnce();
    }
}
