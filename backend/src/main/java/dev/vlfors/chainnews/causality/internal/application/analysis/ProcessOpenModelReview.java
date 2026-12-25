package dev.vlfors.chainnews.causality.internal.application.analysis;

import dev.vlfors.chainnews.BenchmarkDispatchFence;
import dev.vlfors.chainnews.causality.analysisresults.CausalPublicationPolicy;
import dev.vlfors.chainnews.causality.internal.application.port.CausalityClock;
import dev.vlfors.chainnews.causality.internal.application.port.OpenModelAdjudicator;
import dev.vlfors.chainnews.causality.internal.application.port.OpenModelReviewWorkStore;
import dev.vlfors.chainnews.causality.internal.application.port.PaidWorkWindow;
import dev.vlfors.chainnews.causality.internal.domain.CausalAssessment;
import dev.vlfors.chainnews.causality.internal.domain.CausalModelReviewOutcome;
import dev.vlfors.chainnews.causality.internal.domain.CausalModelTier;
import dev.vlfors.chainnews.llmbudget.admission.PaidBudgetBlockedException;

import java.time.Duration;

public final class ProcessOpenModelReview {
    public enum Outcome {
        IDLE,
        COMPLETED,
        RETRY_SCHEDULED,
        BUDGET_BLOCKED
    }

    public record Result(Outcome outcome, String budgetReason) {
        private static Result of(Outcome outcome) {
            return new Result(outcome, null);
        }

        private static Result blocked(String reason) {
            return new Result(Outcome.BUDGET_BLOCKED, reason);
        }
    }

    private final OpenModelReviewWorkStore store;
    private final OpenModelAdjudicator adjudicator;
    private final CausalityClock clock;
    private final Duration lease;
    private final Duration retryBaseDelay;
    private final Duration retryMaxDelay;
    private final int maxAttempts;
    private final ModelReviewSpendLimit spendLimit;
    private final PaidWorkWindow paidWork;
    private static final CausalModelEscalationPolicy ESCALATION = new CausalModelEscalationPolicy();

    public ProcessOpenModelReview(
            OpenModelReviewWorkStore store,
            OpenModelAdjudicator adjudicator,
            CausalityClock clock,
            Duration lease,
            Duration retryBaseDelay,
            int maxAttempts) {
        this(
                store,
                adjudicator,
                clock,
                lease,
                retryBaseDelay,
                retryBaseDelay.multipliedBy(64),
                maxAttempts,
                ModelReviewSpendLimit.unlimited(),
                PaidWorkWindow.unrestricted());
    }

    public ProcessOpenModelReview(
            OpenModelReviewWorkStore store,
            OpenModelAdjudicator adjudicator,
            CausalityClock clock,
            Duration lease,
            Duration retryBaseDelay,
            int maxAttempts,
            ModelReviewSpendLimit spendLimit) {
        this(
                store,
                adjudicator,
                clock,
                lease,
                retryBaseDelay,
                retryBaseDelay.multipliedBy(64),
                maxAttempts,
                spendLimit,
                PaidWorkWindow.unrestricted());
    }

    public ProcessOpenModelReview(
            OpenModelReviewWorkStore store,
            OpenModelAdjudicator adjudicator,
            CausalityClock clock,
            Duration lease,
            Duration retryBaseDelay,
            Duration retryMaxDelay,
            int maxAttempts,
            ModelReviewSpendLimit spendLimit) {
        this(
                store,
                adjudicator,
                clock,
                lease,
                retryBaseDelay,
                retryMaxDelay,
                maxAttempts,
                spendLimit,
                PaidWorkWindow.unrestricted());
    }

    public ProcessOpenModelReview(
            OpenModelReviewWorkStore store,
            OpenModelAdjudicator adjudicator,
            CausalityClock clock,
            Duration lease,
            Duration retryBaseDelay,
            Duration retryMaxDelay,
            int maxAttempts,
            ModelReviewSpendLimit spendLimit,
            PaidWorkWindow paidWork) {
        this.store = store;
        this.adjudicator = adjudicator;
        this.clock = clock;
        this.lease = lease;
        this.retryBaseDelay = retryBaseDelay;
        this.retryMaxDelay = retryMaxDelay;
        this.maxAttempts = maxAttempts;
        this.spendLimit = spendLimit;
        this.paidWork = paidWork;
    }

    public Result runOnce() {
        if (spendLimit.exhausted(clock.now())) {
            store.markBudgetBlocked("DAILY_BUDGET_EXHAUSTED", clock.now());
            return Result.blocked("DAILY_BUDGET_EXHAUSTED");
        }
        var window = paidWork.current();
        if (!window.available()) {
            store.markBudgetBlocked(window.unavailableReason(), clock.now());
            return Result.blocked(window.unavailableReason());
        }
        store.resumeBudgetBlocked(clock.now());
        var claimed = store.claim(clock.now(), lease);
        if (claimed.isEmpty()) return Result.of(Outcome.IDLE);
        var review = claimed.orElseThrow();
        store.markProviderDispatched(review, clock.now());
        OpenModelAdjudication adjudication;
        try {
            adjudication = adjudicator.adjudicate(review);
        } catch (PaidBudgetBlockedException blocked) {
            store.block(review, blocked.reason(), clock.now());
            return Result.blocked(blocked.reason());
        } catch (RuntimeException failure) {
            var diagnostic = diagnostic(failure);
            store.fail(
                    review,
                    diagnostic.code(),
                    diagnostic.stage(),
                    diagnostic.safeDetail(),
                    clock.now(),
                    CausalRetryBackoff.forModelReview(retryBaseDelay, retryMaxDelay, review.attemptCount()),
                    maxAttempts);
            // A terminal open-path review cannot schedule another provider call. Return the remaining
            // full-cycle capacity (normally the possible Sol call) so the paid run can become truly idle.
            if (review.attemptCount() >= maxAttempts) {
                BenchmarkDispatchFence.completeReview(
                        "open:" + review.dossier().hypothesis().paidWorkKey(), false);
            }
            return Result.of(Outcome.RETRY_SCHEDULED);
        }
        var verdict = adjudication.verdict();
        var scheduleSol = review.tier() == CausalModelTier.TERRA && conflicts(review.lunaAssessment(), verdict);
        var decision = scheduleSol ? null : decision(review, verdict);
        // A failed commit leaves the dispatch marker for lease recovery instead of requeueing a paid call.
        store.complete(review, adjudication, scheduleSol, decision, clock.now());
        BenchmarkDispatchFence.completeReview(
                "open:" + review.dossier().hypothesis().paidWorkKey(), scheduleSol);
        return Result.of(Outcome.COMPLETED);
    }

    static boolean conflicts(CausalAssessment luna, ModelReviewVerdict review) {
        return !ESCALATION
                .terraConflicts(
                        review.outcome(),
                        review.relationType(),
                        luna.conclusion().name(),
                        luna.recommendedRelationType() == null
                                ? null
                                : luna.recommendedRelationType().name())
                .isEmpty();
    }

    private static OpenModelReviewWorkStore.OpenDecision decision(
            OpenPendingModelReview review, ModelReviewVerdict verdict) {
        var conclusion = switch (verdict.outcome()) {
            case LLM_ACCEPT -> CausalPublicationPolicy.Conclusion.SUPPORTED;
            case LLM_REJECT -> CausalPublicationPolicy.Conclusion.NOT_SUPPORTED;
            case LLM_UNRESOLVED, TECHNICAL_BLOCKED -> CausalPublicationPolicy.Conclusion.UNDETERMINED;
        };
        var input = review.inputCurrent()
                ? CausalPublicationPolicy.InputState.CURRENT_VALID
                : CausalPublicationPolicy.InputState.STALE;
        var publication = CausalPublicationPolicy.decide(review.dossier().hypothesis(), conclusion, input);
        if (!review.verification().evidenceContractValid()) {
            publication = new CausalPublicationPolicy.Decision(false, null, "EVIDENCE_CONTRACT_INVALID");
        }
        if (publication.publishable()
                && (verdict.relationType() == null
                        || !publication
                                .relationType()
                                .equals(verdict.relationType().name()))) {
            publication = new CausalPublicationPolicy.Decision(false, null, "REVIEW_RELATION_TYPE_MISMATCH");
        }
        return new OpenModelReviewWorkStore.OpenDecision(
                verdict.outcome().name(),
                verdict.relationType() == null ? null : verdict.relationType().name(),
                publication.publishable(),
                publication.reason());
    }

    private static String errorCode(RuntimeException failure) {
        var name = failure.getClass()
                .getSimpleName()
                .replaceAll("[^A-Za-z0-9_]", "_")
                .toUpperCase();
        return (name.isEmpty() ? "OPEN_REVIEW_FAILED" : name).substring(0, Math.min(64, name.length()));
    }

    private static FailureDiagnostic diagnostic(RuntimeException failure) {
        var stage = failure instanceof ReviewSchemaException
                ? "SCHEMA"
                : failure instanceof SemanticContractException
                        ? "SEMANTIC_CONTRACT"
                        : failure instanceof CausalityContractException ? "CAUSALITY_CONTRACT" : "RUNTIME";
        var message = failure.getMessage();
        if (message == null || message.isBlank()) message = "no safe diagnostic supplied";
        var firstLine = message.lines()
                .findFirst()
                .orElse("no safe diagnostic supplied")
                .strip();
        if (firstLine.length() > 512) firstLine = firstLine.substring(0, 512);
        return new FailureDiagnostic(errorCode(failure), stage, firstLine);
    }

    private record FailureDiagnostic(String code, String stage, String safeDetail) {}
}
