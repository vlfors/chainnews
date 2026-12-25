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
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/** Drives planning cycles; without a configured chat model ready work simply waits. */
@Component
@ConditionalOnProperty(prefix = "chainnews.causality", name = "enabled", havingValue = "true", matchIfMissing = true)
class CausalityWorker {
    private static final Logger log = LoggerFactory.getLogger(CausalityWorker.class);
    private static final int MAX_CYCLES_PER_TICK = 8;

    private final AnalyzeCausalBatch analyze;
    private final CausalModelAvailability model;
    private final CausalAnalysisStore store;
    private final CausalityProperties properties;
    private final ProcessModelReview reviews;
    private final AtomicBoolean warned = new AtomicBoolean();
    private final AtomicBoolean budgetWarned = new AtomicBoolean();
    private final AtomicBoolean analysisBudgetWarned = new AtomicBoolean();
    private final AtomicReference<String> openAnalysisBudgetReason = new AtomicReference<>();
    private final AtomicReference<String> openReviewBudgetReason = new AtomicReference<>();
    private final AnalysisSpendLimit analysisSpend;
    private final HydrateOpenCandidate openHydration;
    private final ProcessOpenHypothesisWork openWork;
    private final ProcessOpenModelReview openReviews;

    CausalityWorker(
            AnalyzeCausalBatch analyze,
            CausalModelAvailability model,
            CausalAnalysisStore store,
            CausalityProperties properties,
            ProcessModelReview reviews,
            AnalysisSpendLimit analysisSpend,
            HydrateOpenCandidate openHydration,
            ProcessOpenHypothesisWork openWork,
            ProcessOpenModelReview openReviews) {
        this.analyze = analyze;
        this.model = model;
        this.store = store;
        this.properties = properties;
        this.reviews = reviews;
        this.analysisSpend = analysisSpend;
        this.openHydration = openHydration;
        this.openWork = openWork;
        this.openReviews = openReviews;
    }

    @Scheduled(fixedDelayString = "${chainnews.causality.worker-delay:PT1S}")
    void dispatch() {
        hydrateOpenCandidates();
        if (!model.available()) {
            warnUnavailable();
            return;
        }
        if (properties.adjudicationEnabled() && BenchmarkDispatchFence.stageOpen(BenchmarkDispatchFence.Stage.REVIEW))
            review();
        if (BenchmarkDispatchFence.stageOpen(BenchmarkDispatchFence.Stage.ANALYSIS)) analyze();
    }

    void analyze() {
        if (!model.available()) {
            warnUnavailable();
            return;
        }
        if (analysisSpend.exhausted(Instant.now())) {
            if (analysisBudgetWarned.compareAndSet(false, true)) {
                log.warn("causal analysis paused: analysis daily budget is exhausted");
            }
            return;
        }
        analysisBudgetWarned.set(false);
        for (int cycle = 0; cycle < MAX_CYCLES_PER_TICK; cycle++) {
            try {
                var outcome = openWork.runOnce();
                if (outcome.outcome() == ProcessOpenHypothesisWork.Outcome.BUDGET_BLOCKED) {
                    warnBudgetReason(openAnalysisBudgetReason, "open causal analysis", outcome.budgetReason());
                    break;
                }
                openAnalysisBudgetReason.set(null);
                if (outcome.outcome() == ProcessOpenHypothesisWork.Outcome.IDLE) break;
            } catch (RuntimeException failure) {
                log.warn(
                        "open causal analysis cycle failed error={}",
                        failure.getClass().getSimpleName());
                break;
            }
        }
        for (int cycle = 0; cycle < MAX_CYCLES_PER_TICK; cycle++) {
            try {
                var outcome = analyze.runOnce();
                if (outcome == AnalyzeCausalBatch.Outcome.IDLE
                        || outcome == AnalyzeCausalBatch.Outcome.WAITING_FOR_HISTORY
                        || outcome == AnalyzeCausalBatch.Outcome.BUDGET_BLOCKED) return;
            } catch (RuntimeException failure) {
                log.warn(
                        "causal analysis cycle failed error={}",
                        failure.getClass().getSimpleName());
                return;
            }
        }
    }

    private void hydrateOpenCandidates() {
        for (int cycle = 0; cycle < MAX_CYCLES_PER_TICK; cycle++) {
            try {
                if (openHydration.runOnce() == HydrateOpenCandidate.Outcome.IDLE) return;
            } catch (RuntimeException failure) {
                log.warn(
                        "open causal endpoint hydration failed error={}",
                        failure.getClass().getSimpleName());
                return;
            }
        }
    }

    private void warnUnavailable() {
        if (warned.compareAndSet(false, true)) {
            log.warn("causal analysis is waiting: no chat model is configured; with an LLM profile "
                    + "(openrouter or local) set CHAINNEWS_CAUSALITY_STANDARD_MODEL, "
                    + "CHAINNEWS_EVENT_EXTRACTION_ENABLED=true or CHAINNEWS_CAUSALITY_ADJUDICATION_ENABLED=true");
        }
    }

    void review() {
        runReviews();
    }

    private void runReviews() {
        for (int cycle = 0; cycle < MAX_CYCLES_PER_TICK && reviews.redriveTechnical(); cycle++) {}
        for (int cycle = 0; cycle < MAX_CYCLES_PER_TICK; cycle++) {
            try {
                var outcome = reviews.runOnce();
                if (outcome == ProcessModelReview.Outcome.BUDGET_BLOCKED) {
                    if (budgetWarned.compareAndSet(false, true)) {
                        log.warn("causal model review paused: paid dispatch is budget-blocked");
                    }
                    return;
                }
                budgetWarned.set(false);
                if (outcome == ProcessModelReview.Outcome.IDLE) break;
            } catch (RuntimeException failure) {
                log.warn(
                        "causal model review cycle failed error={}",
                        failure.getClass().getSimpleName());
                return;
            }
        }
        for (int cycle = 0; cycle < MAX_CYCLES_PER_TICK; cycle++) {
            try {
                var outcome = openReviews.runOnce();
                if (outcome.outcome() == ProcessOpenModelReview.Outcome.BUDGET_BLOCKED) {
                    warnBudgetReason(openReviewBudgetReason, "open causal review", outcome.budgetReason());
                    return;
                }
                openReviewBudgetReason.set(null);
                if (outcome.outcome() == ProcessOpenModelReview.Outcome.IDLE) return;
            } catch (RuntimeException failure) {
                log.warn(
                        "open causal review cycle failed error={}",
                        failure.getClass().getSimpleName());
                return;
            }
        }
    }

    private void warnBudgetReason(AtomicReference<String> previous, String lane, String rawReason) {
        var reason = rawReason == null || rawReason.isBlank() ? "UNSPECIFIED_BUDGET_BLOCK" : rawReason;
        reason = reason.replaceAll("[^A-Za-z0-9_:-]", "_");
        if (reason.length() > 96) reason = reason.substring(0, 96);
        var old = previous.getAndSet(reason);
        if (!reason.equals(old)) log.warn("{} paused: reason={}", lane, reason);
    }

    /** Retention removes only raw technical payloads; headers, results and outbox audit stay. */
    @Scheduled(fixedDelayString = "PT1H", initialDelayString = "PT5M")
    void retention() {
        var removed = store.deleteTechnicalPayloadBefore(Instant.now().minus(properties.technicalPayloadRetention()));
        if (removed > 0) log.info("causal analysis retention cleared rawPayloads={}", removed);
    }
}
